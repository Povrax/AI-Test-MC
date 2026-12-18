package com.povrax.aicompanion.gametest;

import java.util.List;

import com.povrax.aicompanion.ai.combat.CompanionCombatGoal;
import com.povrax.aicompanion.ai.cookie.TestCookie;
import com.povrax.aicompanion.ai.follow.CompanionFollowGoal;
import com.povrax.aicompanion.ai.follow.CompanionTemptGoal;
import com.povrax.aicompanion.ai.locomotion.CompanionLocomotion;
import com.povrax.aicompanion.ai.locomotion.CompanionSpeeds;
import com.povrax.aicompanion.ai.locomotion.HazardScanner;
import com.povrax.aicompanion.ai.locomotion.ParkourPlanner;
import com.povrax.aicompanion.ai.locomotion.ParkourRoute;
import com.povrax.aicompanion.ai.locomotion.WaterAssist;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.registry.ModEntities;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import net.fabricmc.fabric.api.gametest.v1.GameTest;

/**
 * Server-side game tests for the cookie-fetch command, the multi-hop 3D
 * parkour planner, landing physics (safe drops, water landings, landing
 * brake inputs), the hard hazard buffer, water assists and the vanilla player
 * speed caps.
 *
 * <p>The default {@code fabric-gametest-api-v1:empty} structure is an 8x8x8
 * air region whose floor (the world surface) sits at relative y=-1, so every
 * course below fully clears its working columns from y=-1 up to y=9 before
 * building — tests never depend on what the world or template contains.
 */
public final class CompanionParkourGameTest {
	private static final BlockPos SPAWN_POS = new BlockPos(4, 1, 4);

	/** Clears a column area from y=-1 (world surface) to y=9 (above headroom). */
	private static void clearArea(GameTestHelper helper, int minX, int maxX, int minZ, int maxZ) {
		for (int x = minX; x <= maxX; x++) {
			for (int z = minZ; z <= maxZ; z++) {
				for (int y = -1; y <= 9; y++) {
					helper.setBlock(new BlockPos(x, y, z), Blocks.AIR);
				}
			}
		}
	}

	/**
	 * {@link ParkourPlanner#plan} carries a wall-clock budget, so a single
	 * call can come back {@code null} when a CI runner stalls mid-search
	 * even though the route plainly exists (the lava-corridor course has
	 * been lost this way more than once at both 8ms and 15ms). Retry in
	 * the same tick — the follow-up call runs warm — so the assertion
	 * tests the route, not the runner's schedule. A genuine planner
	 * regression still fails, because it fails every attempt.
	 */
	private static List<ParkourPlanner.Step> planRoute(GameTestHelper helper, BlockPos start, BlockPos goal) {
		for (int attempt = 0; attempt < 3; attempt++) {
			List<ParkourPlanner.Step> steps = ParkourPlanner.plan(helper.getLevel(), start, goal, 24);
			if (steps != null) {
				return steps;
			}
		}
		return null;
	}

	private static String columnDump(GameTestHelper helper, int x, int z) {
		StringBuilder row = new StringBuilder();
		for (int y = -1; y <= 7; y++) {
			BlockState state = helper.getBlockState(new BlockPos(x, y, z));
			row.append(y).append('=').append(state.getBlock().toString().replace("Block[", "").replace("]", ""))
					.append(' ');
		}
		return row.toString();
	}

	// ------------------------------------------------------------------
	// Test cookie
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 60)
	public void testCookieCarriesGlintComponent(GameTestHelper helper) {
		ItemStack stack = TestCookie.create();
		helper.assertTrue(stack.is(Items.COOKIE),
				Component.literal("test cookie should be a cookie, got " + stack));
		helper.assertTrue(Boolean.TRUE.equals(stack.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE)),
				Component.literal("test cookie should carry the enchantment glint override"));
		helper.assertTrue(TestCookie.isTestCookie(stack),
				Component.literal("isTestCookie should accept the created stack"));
		helper.assertTrue(!TestCookie.isTestCookie(new ItemStack(Items.COOKIE)),
				Component.literal("isTestCookie should reject a plain cookie"));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void cookieFinderRespectsRadiusAndGlint(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		ItemEntity glinted = helper.spawn(EntityTypes.ITEM, new BlockPos(6, 1, 4));
		glinted.setItem(TestCookie.create());

		ItemEntity found = TestCookie.findNearby(helper.getLevel(), companion.blockPosition(), 32);
		helper.assertTrue(found == glinted,
				Component.literal("a glinted cookie within 32 blocks should be found, got " + found));

		helper.assertTrue(TestCookie.findNearby(helper.getLevel(), companion.blockPosition(), 1) == null,
				Component.literal("a cookie beyond the search radius must not be found"));

		// A plain (non-glinted) cookie is never picked up. The post-discard
		// search uses a local radius: tests share one world, so another
		// test's tagged cookie may legitimately sit within 32 blocks.
		glinted.discard();
		ItemEntity plain = helper.spawn(EntityTypes.ITEM, new BlockPos(6, 1, 4));
		plain.setItem(new ItemStack(Items.COOKIE));
		helper.assertTrue(TestCookie.findNearby(helper.getLevel(), companion.blockPosition(), 6) == null,
				Component.literal("plain cookies must be ignored"));
		plain.discard();
		helper.succeed();
	}

	// ------------------------------------------------------------------
	// Multi-hop planner
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 60)
	public void plannerCrossesTwoGapsWithJumpEdges(GameTestHelper helper) {
		// Two-gap course inside the 8x8 structure: platforms of stone at y=4
		// (feet y=5) over z=1..6, gaps at x=2 and x=5. Everything else in the
		// working area is cleared (including the world surface at y=-1) so no
		// walk-around or walk-under route can exist — the planner must jump.
		clearArea(helper, 0, 7, 0, 7);
		for (int x : new int[] {0, 1, 3, 4, 6, 7}) {
			for (int z = 1; z <= 6; z++) {
				helper.setBlock(new BlockPos(x, 4, z), Blocks.STONE);
			}
		}

		BlockPos start = helper.absolutePos(new BlockPos(0, 5, 4));
		BlockPos goal = helper.absolutePos(new BlockPos(7, 5, 4));
		System.out.println("[phase1-debug] planner start=" + start + " goal=" + goal
				+ " bounds=" + helper.getBounds()
				+ " col0=" + columnDump(helper, 0, 4)
				+ " col2=" + columnDump(helper, 2, 4)
				+ " col7=" + columnDump(helper, 7, 4));
		List<ParkourPlanner.Step> steps = planRoute(helper, start, goal);

		helper.assertTrue(steps != null && !steps.isEmpty(),
				Component.literal("planner should find a route across two gaps"));
		int jumps = 0;
		for (ParkourPlanner.Step step : steps) {
			if (step.jump()) {
				jumps++;
			}
		}
		helper.assertTrue(jumps == 2,
				Component.literal("route should contain exactly two jump edges, got " + jumps
						+ " in " + steps.size() + " steps"));
		ParkourPlanner.Step last = steps.get(steps.size() - 1);
		helper.assertTrue(last.pos().equals(goal),
				Component.literal("final step should be the goal, got " + last.pos()));
		helper.assertTrue(!last.jump(),
				Component.literal("goal approach should be a walk step"));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void hazardBufferShapesLavaRoutes(GameTestHelper helper) {
		// Platform y=4 (feet y=5) over z=1..6 within the 8x8 structure, with a
		// three-block-wide lava wall at x=4..6 — too wide to jump (the planner
		// may never hop over buffered hazard), leaving only the z=4..6 side of
		// the wall open for the detour.
		clearArea(helper, 0, 7, 0, 7);
		for (int x = 0; x <= 7; x++) {
			for (int z = 1; z <= 6; z++) {
				helper.setBlock(new BlockPos(x, 4, z), Blocks.STONE);
			}
		}
		for (int x = 4; x <= 6; x++) {
			for (int z = 1; z <= 3; z++) {
				helper.setBlock(new BlockPos(x, 4, z), Blocks.LAVA);
				helper.setBlock(new BlockPos(x, 5, z), Blocks.LAVA);
			}
		}

		BlockPos start = helper.absolutePos(new BlockPos(0, 5, 4));
		// Goal sits on the far side at z=5: z=4 would hug the wall's z=3 end
		// (0.7 blocks away, inside the hazard buffer) and be unroutable.
		BlockPos goal = helper.absolutePos(new BlockPos(7, 5, 5));
		List<ParkourPlanner.Step> openRoute = planRoute(helper, start, goal);
		helper.assertTrue(openRoute != null,
				Component.literal("an opening in the lava wall must stay routable"));
		for (ParkourPlanner.Step step : openRoute) {
			helper.assertTrue(!HazardScanner.isWithinHazardBuffer(helper.getLevel(), step.pos()),
					Component.literal("no route node may sit inside the hazard buffer, got "
							+ step.pos().toShortString()));
		}

		// Close the opening: the wall now spans the whole platform.
		for (int x = 4; x <= 6; x++) {
			for (int z = 4; z <= 6; z++) {
				helper.setBlock(new BlockPos(x, 4, z), Blocks.LAVA);
				helper.setBlock(new BlockPos(x, 5, z), Blocks.LAVA);
			}
		}
		List<ParkourPlanner.Step> blockedRoute = planRoute(helper, start, goal);
		helper.assertTrue(blockedRoute == null,
				Component.literal("a full lava wall must yield no route, got " + blockedRoute));

		helper.assertTrue(HazardScanner.isWithinHazardBuffer(helper.getLevel(),
						helper.absolutePos(new BlockPos(3, 5, 4))),
				Component.literal("standing next to the wall must be inside the buffer"));
		helper.assertTrue(!HazardScanner.isWithinHazardBuffer(helper.getLevel(),
						helper.absolutePos(new BlockPos(1, 5, 4))),
				Component.literal("two blocks away must be outside the buffer"));
		helper.succeed();
	}

	// ------------------------------------------------------------------
	// Landing physics inputs
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 60)
	public void safeDropOfThreeIsJumpable(GameTestHelper helper) {
		// Start platform at y=4 (feet y=5); gap at x=1..2; landing floor at y=1
		// (a three-block drop) at x=3.
		clearArea(helper, 0, 3, 3, 5);
		helper.setBlock(new BlockPos(0, 4, 4), Blocks.STONE);
		helper.setBlock(new BlockPos(3, 1, 4), Blocks.STONE);

		BlockPos feet = helper.absolutePos(new BlockPos(0, 5, 4));
		HazardScanner.GapResult gap = HazardScanner.scanGap(helper.getLevel(), feet, new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(gap.jump(), Component.literal("a three-block safe drop should be jumpable, got " + gap));
		helper.assertTrue(gap.gapLength() == 2,
				Component.literal("gap should span the two cleared columns, got " + gap.gapLength()));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void dropBeyondScanDepthIsRejected(GameTestHelper helper) {
		// Same course, but the only landing floor sits at y=0 — below the
		// four-block scan depth (feet y=5 scans y=5..1), so the drop reads as
		// void and no jump may be offered.
		clearArea(helper, 0, 4, 3, 5);
		helper.setBlock(new BlockPos(0, 4, 4), Blocks.STONE);
		helper.setBlock(new BlockPos(3, 0, 4), Blocks.STONE);

		BlockPos feet = helper.absolutePos(new BlockPos(0, 5, 4));
		HazardScanner.GapResult gap = HazardScanner.scanGap(helper.getLevel(), feet, new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(!gap.jump(),
				Component.literal("a drop below the scan depth must not be jumped, got " + gap));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void landingInWaterIsAllowed(GameTestHelper helper) {
		// Lane at z=6: gap at x=1..2, water column at x=3 (surface at y=4,
		// one block below the feet level) — water forgives the depth.
		clearArea(helper, 0, 3, 6, 6);
		helper.setBlock(new BlockPos(0, 4, 6), Blocks.STONE);
		for (int y = 1; y <= 4; y++) {
			helper.setBlock(new BlockPos(3, y, 6), Blocks.WATER);
		}

		BlockPos feet = helper.absolutePos(new BlockPos(0, 5, 6));
		System.out.println("[phase1-debug] water feet=" + feet
				+ " col0=" + columnDump(helper, 0, 6)
				+ " col1=" + columnDump(helper, 1, 6)
				+ " col3=" + columnDump(helper, 3, 6));
		HazardScanner.GapResult gap = HazardScanner.scanGap(helper.getLevel(), feet, new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(gap.jump(), Component.literal("landing in water should be allowed, got " + gap));
		helper.assertTrue(gap.landing().getY() == helper.absolutePos(new BlockPos(3, 5, 6)).getY(),
				Component.literal("water landing should sit at the surface column, got " + gap.landing()));
		helper.succeed();
	}

	// ------------------------------------------------------------------
	// Water assists
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 60)
	public void waterAssistMath(GameTestHelper helper) {
		helper.assertTrue(WaterAssist.shouldClimb(true, true, true),
				Component.literal("swimming + colliding + going somewhere should climb"));
		helper.assertTrue(!WaterAssist.shouldClimb(true, false, true),
				Component.literal("no collision means no climb"));
		helper.assertTrue(!WaterAssist.shouldClimb(false, true, true),
				Component.literal("only swimmers climb"));
		helper.assertTrue(!WaterAssist.shouldClimb(true, true, false),
				Component.literal("no destination means no climb"));
		helper.assertTrue(WaterAssist.SHORE_CLIMB_POWER == 0.42,
				Component.literal("shore climb must use the 0.42 jump power"));

		Vec3 down = WaterAssist.diveVelocity(new Vec3(0.0, 10.0, 0.0), new Vec3(3.0, 5.0, 0.0));
		helper.assertTrue(down.y < 0.0, Component.literal("diving at a lower target must descend, got " + down));
		double horizontal = Math.sqrt(down.x * down.x + down.z * down.z);
		helper.assertTrue(Math.abs(horizontal - WaterAssist.DIVE_HORIZONTAL_SPEED) < 1.0E-6,
				Component.literal("dive should close in horizontally at the fixed swim speed, got " + horizontal));

		Vec3 up = WaterAssist.diveVelocity(new Vec3(0.0, 5.0, 0.0), new Vec3(0.0, 12.0, 0.0));
		helper.assertTrue(up.y > 0.0, Component.literal("diving at a higher target must ascend, got " + up));
		helper.succeed();
	}

	// ------------------------------------------------------------------
	// Vanilla speed caps
	// ------------------------------------------------------------------

	// ------------------------------------------------------------------
	// Phase-1 fixes: corridor guardrail, null-safe cookie, step-ups,
	// diagonal jumps, cliff descent, calibrated sprint
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 60)
	public void hazardCorridorCentersInsteadOfPushing(GameTestHelper helper) {
		// One-block-wide stone lane at z=4 with lava on BOTH sides (z=3, z=5).
		clearArea(helper, 0, 5, 2, 6);
		for (int x = 0; x <= 5; x++) {
			helper.setBlock(new BlockPos(x, 0, 4), Blocks.STONE);
			helper.setBlock(new BlockPos(x, 0, 3), Blocks.LAVA);
			helper.setBlock(new BlockPos(x, 1, 3), Blocks.LAVA);
			helper.setBlock(new BlockPos(x, 0, 5), Blocks.LAVA);
			helper.setBlock(new BlockPos(x, 1, 5), Blocks.LAVA);
		}

		BlockPos corridorFeet = helper.absolutePos(new BlockPos(2, 1, 4));
		helper.assertTrue(HazardScanner.isHazardCorridor(helper.getLevel(), corridorFeet),
				Component.literal("lava on both sides must classify as a hazard corridor"));

		// Off-centre in x: the nudge pulls toward the exact block centre (x+0.5).
		Vec3 nudge = HazardScanner.corridorCenterNudge(helper.getLevel(),
				corridorFeet.getX() + 0.3, corridorFeet.getZ() + 0.5, corridorFeet);
		helper.assertTrue(nudge.x > 0.0,
				Component.literal("centre align must pull toward x+0.5, got " + nudge));
		helper.assertTrue(Math.abs(nudge.z) < 1.0E-6,
				Component.literal("already centred in z — no lateral component, got " + nudge));

		// In the middle of the corridor the opposing hazard pushes cancel, so
		// the guardrail never stalls forward movement.
		helper.assertTrue(HazardScanner.hazardRepulsion(helper.getLevel(), corridorFeet,
				corridorFeet.getX() + 0.5, corridorFeet.getZ() + 0.5).lengthSqr() < 1.0E-6,
				Component.literal("opposing corridor pushes must cancel at the centre"));

		// Contact-range threshold: a single lava wall one block away is silent…
		clearArea(helper, 0, 5, 7, 7);
		for (int x = 0; x <= 4; x++) {
			helper.setBlock(new BlockPos(x, 0, 7), Blocks.STONE);
		}
		helper.setBlock(new BlockPos(5, 0, 7), Blocks.LAVA);
		helper.setBlock(new BlockPos(5, 1, 7), Blocks.LAVA);
		// Contact-only range: a block away never pushes, and even the
		// ADJACENT block's centre (0.5 from the face) stays silent — the
		// companion must actually touch the hazard before it is shoved.
		BlockPos awayFromWall = helper.absolutePos(new BlockPos(3, 1, 7));
		helper.assertTrue(HazardScanner.hazardRepulsion(helper.getLevel(), awayFromWall,
				awayFromWall.getX() + 0.5, awayFromWall.getZ() + 0.5).lengthSqr() < 1.0E-8,
				Component.literal("no push a block away from the wall"));
		BlockPos adjacentBlock = helper.absolutePos(new BlockPos(4, 1, 7));
		helper.assertTrue(HazardScanner.hazardRepulsion(helper.getLevel(), adjacentBlock,
				adjacentBlock.getX() + 0.5, adjacentBlock.getZ() + 0.5).lengthSqr() < 1.0E-8,
				Component.literal("the adjacent block's centre (0.5 gap) must not push"));
		Vec3 push = HazardScanner.hazardRepulsion(helper.getLevel(), adjacentBlock,
				adjacentBlock.getX() + 0.8, adjacentBlock.getZ() + 0.5);
		helper.assertTrue(push.lengthSqr() > 1.0E-8 && push.x < 0.0,
				Component.literal("real contact must push away from the lava (-x), got " + push));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void testCookieDetectionIsNullSafe(GameTestHelper helper) {
		helper.assertTrue(!TestCookie.isTestCookie(null),
				Component.literal("a null stack must never be a test cookie — and must not throw"));
		helper.assertTrue(!TestCookie.isTestCookie(ItemStack.EMPTY),
				Component.literal("an empty stack is not a test cookie"));
		ItemEntity broken = helper.spawn(EntityTypes.ITEM, new BlockPos(5, 1, 4));
		broken.setItem(ItemStack.EMPTY);
		helper.assertTrue(TestCookie.findNearby(helper.getLevel(), helper.absolutePos(new BlockPos(4, 1, 4)), 32) == null,
				Component.literal("an item entity with an empty stack must be skipped without an NPE"));
		broken.discard();
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void stepUpJumpOntoHigherLedge(GameTestHelper helper) {
		// Floor at y=0 (feet y=1) with a ledge one block higher at x=2..3.
		clearArea(helper, 0, 4, 3, 5);
		helper.setBlock(new BlockPos(0, 0, 4), Blocks.STONE);
		helper.setBlock(new BlockPos(1, 0, 4), Blocks.STONE);
		helper.setBlock(new BlockPos(2, 1, 4), Blocks.STONE);
		helper.setBlock(new BlockPos(3, 1, 4), Blocks.STONE);

		// scanGap asks for a +1 step-up hop (gap length zero — no void columns).
		BlockPos feet = helper.absolutePos(new BlockPos(1, 1, 4));
		HazardScanner.GapResult gap = HazardScanner.scanGap(helper.getLevel(), feet, new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(gap.jump(),
				Component.literal("an adjacent +1 ledge should request a step-up jump, got " + gap));
		helper.assertTrue(gap.gapLength() == 0,
				Component.literal("a step-up spans no gap columns, got " + gap.gapLength()));
		helper.assertTrue(gap.landing().getY() == helper.absolutePos(new BlockPos(2, 1, 4)).getY(),
				Component.literal("the landing is the ledge floor, got " + gap.landing()));

		// Planner: the +1 step-up becomes a jump edge, never an unwalkable walk edge.
		List<ParkourPlanner.Step> steps = planRoute(helper,
				helper.absolutePos(new BlockPos(0, 1, 4)),
				helper.absolutePos(new BlockPos(3, 2, 4)));
		helper.assertTrue(steps != null && !steps.isEmpty(),
				Component.literal("planner should route onto the ledge"));
		int jumps = 0;
		for (ParkourPlanner.Step step : steps) {
			if (step.jump()) {
				jumps++;
			}
		}
		helper.assertTrue(jumps == 1,
				Component.literal("exactly one step-up jump expected, got " + jumps + " in " + steps));
		helper.assertTrue(steps.get(steps.size() - 1).pos().equals(helper.absolutePos(new BlockPos(3, 2, 4))),
				Component.literal("final step should be the ledge goal, got "
						+ steps.get(steps.size() - 1).pos()));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void diagonalJumpBetweenIslands(GameTestHelper helper) {
		// Two floating islands offset diagonally: A at x0..1/z4..5, B at
		// x3..4/z6..7 (both y=4). The only connection is the non-square
		// diagonal jump (+2, +1) from A's corner to B's corner.
		clearArea(helper, 0, 6, 0, 7);
		for (int x = 0; x <= 1; x++) {
			for (int z = 4; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 4, z), Blocks.STONE);
			}
		}
		for (int x = 3; x <= 4; x++) {
			for (int z = 6; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 4, z), Blocks.STONE);
			}
		}

		BlockPos start = helper.absolutePos(new BlockPos(1, 5, 5));
		BlockPos goal = helper.absolutePos(new BlockPos(3, 5, 6));
		List<ParkourPlanner.Step> steps = planRoute(helper, start, goal);
		helper.assertTrue(steps != null && !steps.isEmpty(),
				Component.literal("planner should connect the islands with a diagonal jump"));
		helper.assertTrue(steps.size() == 1,
				Component.literal("the direct diagonal jump should be the only step, got " + steps));
		ParkourPlanner.Step jump = steps.get(0);
		helper.assertTrue(jump.jump(), Component.literal("the island crossing must be a jump edge"));
		int dx = jump.pos().getX() - start.getX();
		int dz = jump.pos().getZ() - start.getZ();
		helper.assertTrue(dx != 0 && dz != 0,
				Component.literal("jump must be diagonal (both axes), got dx=" + dx + " dz=" + dz));
		helper.assertTrue(jump.pos().equals(goal),
				Component.literal("diagonal jump must land on the goal, got " + jump.pos()));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void cliffDescentChainsThreeBlockDrops(GameTestHelper helper) {
		// A cliff: plateau y=6 (x0..2), mid ledge y=3 (x3..5), bottom y=0
		// (x6..7) — the owner waits seven blocks below at the bottom.
		clearArea(helper, 0, 7, 2, 6);
		for (int x = 0; x <= 2; x++) {
			for (int z = 3; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 6, z), Blocks.STONE);
			}
		}
		for (int x = 3; x <= 5; x++) {
			for (int z = 3; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 3, z), Blocks.STONE);
			}
		}
		for (int x = 6; x <= 7; x++) {
			for (int z = 3; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}

		BlockPos start = helper.absolutePos(new BlockPos(0, 7, 4));
		BlockPos goal = helper.absolutePos(new BlockPos(7, 1, 4));
		List<ParkourPlanner.Step> steps = planRoute(helper, start, goal);
		helper.assertTrue(steps != null && !steps.isEmpty(),
				Component.literal("cliff descent must find step-down ledges"));
		helper.assertTrue(steps.get(steps.size() - 1).pos().equals(goal),
				Component.literal("descent must reach the owner, got "
						+ steps.get(steps.size() - 1).pos()));

		int previousY = start.getY();
		boolean descended = false;
		for (ParkourPlanner.Step step : steps) {
			int drop = previousY - step.pos().getY();
			helper.assertTrue(drop <= 3,
					Component.literal("no step may drop more than3 blocks, got " + drop
							+ " at " + step.pos().toShortString()));
			if (step.pos().getY() < previousY) {
				descended = true;
			}
			previousY = step.pos().getY();
		}
		helper.assertTrue(descended,
				Component.literal("the route must actually descend toward the owner"));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void sprintSpeedMatchesVanillaPlayer(GameTestHelper helper) {
		// Wide flat stone lane (avoids narrow-path damping). Pathfinding only
		// sees LOADED chunks (PathNavigationRegion uses getChunkNow), so the
		// lane's chunks are force-loaded before anything is placed in them.
		helper.getLevel().getChunk(helper.absolutePos(new BlockPos(1, 0, 4)));
		helper.getLevel().getChunk(helper.absolutePos(new BlockPos(8, 0, 4)));
		helper.getLevel().getChunk(helper.absolutePos(new BlockPos(12, 0, 4)));
		clearArea(helper, 0, 12, 0, 7);
		for (int x = 0; x <= 12; x++) {
			for (int z = 1; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		helper.assertBlockPresent(Blocks.STONE, new BlockPos(12, 0, 4));

		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, new BlockPos(1, 1, 4));
		CompanionSpeeds.setSprinting(companion, true);
		helper.assertTrue(CompanionSpeeds.hasSprintModifier(companion),
				Component.literal("sprinting must apply the1.25x attribute multiplier"));
		// Navigation targets are WORLD coordinates — convert the lane's end
		// through absolutePos or the path runs toward the world origin.
		BlockPos laneEnd = helper.absolutePos(new BlockPos(12, 1, 4));
		double startX = companion.getX();
		boolean[] pathStarted = new boolean[1];
		// moveTo only works once the companion is on the ground — createPath
		// rejects calls while canUpdatePath() (onGround) is false. Test ticks
		// and world entity ticks interleave, so wait a few ticks for the
		// first physics step to land the companion on the floor.
		helper.runAfterDelay(3, () -> pathStarted[0] = companion.getNavigation().moveTo(
				laneEnd.getX() + 0.5, laneEnd.getY(), laneEnd.getZ() + 0.5, CompanionSpeeds.SPRINT_NAV));
		helper.runAfterDelay(5, () -> helper.assertTrue(companion.onGround(),
				Component.literal("companion must be grounded by tick5 (y=" + companion.getY()
						+ ", x=" + companion.getX() + ", pathStarted=" + pathStarted[0] + ")")));

		double[] sampleX = new double[2];
		helper.runAfterDelay(8, () -> sampleX[0] = companion.getX());
		helper.runAfterDelay(18, () -> sampleX[1] = companion.getX());
		helper.runAfterDelay(20, () -> {
			helper.assertTrue(pathStarted[0],
					Component.literal("navigation must accept the sprint path to the lane end"));
			helper.assertTrue(!companion.getNavigation().isDone(),
					Component.literal("the sprint path must still be in progress at tick20"));
			helper.assertTrue(companion.getX() - startX > 2.5,
					Component.literal("companion must be moving by tick20, travelled "
							+ (companion.getX() - startX) + " blocks"));
		});
		helper.runAfterDelay(40, () -> {
			// Primary window: ticks8-18 (steady state before any parkour
			// landing brake can contaminate it). Late window is reported.
			double earlyRate = (sampleX[1] - sampleX[0]) / 0.5; // m/s over ticks8-18
			double lateRate = companion.getX() - sampleX[1];
			helper.assertTrue(CompanionSpeeds.hasSprintModifier(companion),
					Component.literal("sprint modifier must stay applied through the window"));
			helper.assertTrue(earlyRate >= 4.9 && earlyRate <= 6.3,
					Component.literal("sprint must match the vanilla player's ~5.6 m/s, measured "
							+ earlyRate + " m/s (late=" + lateRate + ", y="
							+ companion.getY() + ", vy=" + companion.getDeltaMovement().y
							+ ", navDone=" + companion.getNavigation().isDone()
							+ ")\ntracker:\n" + companion.getDebugTracker().tailText(8)));
			helper.succeed();
		});
	}

	@GameTest(maxTicks = 60)
	public void speedCapsMatchVanillaPlayerPhysics(GameTestHelper helper) {
		helper.assertTrue(CompanionSpeeds.VANILLA_PLAYER_SPRINT_MS == 5.6,
				Component.literal("vanilla player sprint reference must be5.6 m/s"));
		helper.assertTrue(CompanionSpeeds.SPRINT_ATTRIBUTE_MULTIPLIER == 1.25,
				Component.literal("sprint attribute multiplier must be1.25x"));
		helper.assertTrue(CompanionSpeeds.WALK_NAV == 1.0,
				Component.literal("walk navigation must stay at the vanilla1.0x"));
		helper.assertTrue(CompanionFollowGoal.SPRINT_SPEED == CompanionSpeeds.SPRINT_NAV,
				Component.literal("follow sprint must use the calibrated modifier"));
		helper.assertTrue(CompanionFollowGoal.WALK_SPEED == 1.0,
				Component.literal("follow walk must stay at vanilla1.0x"));
		helper.assertTrue(CompanionCombatGoal.APPROACH_SPEED <= CompanionSpeeds.SPRINT_NAV + 1.0E-9
						&& CompanionCombatGoal.FLEE_SPEED <= CompanionSpeeds.SPRINT_NAV + 1.0E-9
						&& CompanionCombatGoal.RING_SPEED <= CompanionSpeeds.WALK_NAV,
				Component.literal("combat speeds must stay within the calibrated envelope"));
		helper.assertTrue(HazardScanner.HAZARD_CLEARANCE == 1.2,
				Component.literal("hazard clearance must be the hard1.2-block buffer"));
		helper.assertTrue(HazardScanner.GUARDRAIL_PUSH_DISTANCE == 0.35,
				Component.literal("active guardrail push must be contact-only at0.35"));
		helper.assertTrue(CompanionTemptGoal.DETECT_RANGE == 28.0,
				Component.literal("hand-held food tempt range must be28 blocks"));
		helper.succeed();
	}

	// ------------------------------------------------------------------
	// F8 review round: fetch NPE, fake gap hops, corridor corners,
	// westbound 3-block gaps, powder snow
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 60)
	public void cookieFetchGoalNeverThrowsWithoutTracker(GameTestHelper helper) {
		// Goals are constructed from the Mob constructor via registerGoals(),
		// which runs BEFORE the entity's debugTracker field initializes — a
		// tracker captured in the goal constructor stayed null and every
		// record threw an NPE that froze the companion while fetching.
		clearArea(helper, 0, 7, 0, 7);
		for (int x = 0; x <= 7; x++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(1, 1, 4));
		ItemEntity cookie = helper.spawn(EntityTypes.ITEM, new BlockPos(4, 1, 4));
		cookie.setItem(TestCookie.create());

		helper.runAfterDelay(40, () -> {
			helper.assertTrue(companion.getDebugTracker().getErrorCount() == 0,
					Component.literal("cookie goals must run without NPEs, last error: "
							+ companion.getDebugTracker().getLastError()));
			helper.assertTrue(companion.getDebugTracker().tailText(50).contains("chasing test cookie"),
					Component.literal("fetch goal should chase the tagged test cookie, tail: "
							+ companion.getDebugTracker().tailText(50)));
			helper.succeed();
		});
	}

	@GameTest(maxTicks = 60)
	public void plainCookieIsIgnoredByFetchGoal(GameTestHelper helper) {
		// The fetch goal reacts ONLY to the custom-tagged test cookie — a
		// plain cookie lying on the ground must never start a chase.
		clearArea(helper, 0, 7, 0, 7);
		for (int x = 0; x <= 7; x++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(1, 1, 4));
		ItemEntity plain = helper.spawn(EntityTypes.ITEM, new BlockPos(4, 1, 4));
		plain.setItem(new ItemStack(Items.COOKIE));

		helper.runAfterDelay(30, () -> {
			// Local radius only: game tests share one world, so a tagged
			// cookie from a parallel test may sit within 32 blocks — the tag
			// gate is proven against the plain cookie at our feet (3 blocks).
			helper.assertTrue(TestCookie.findNearby(helper.getLevel(), companion.blockPosition(), 4) == null,
					Component.literal("a plain cookie must never pass the tag gate"));
			helper.assertTrue(companion.getDebugTracker().getErrorCount() == 0,
					Component.literal("no goal may throw, last error: "
							+ companion.getDebugTracker().getLastError()));
			helper.succeed();
		});
	}

	@GameTest(maxTicks = 60)
	public void flatSlopeAndSeamScansNeverHop(GameTestHelper helper) {
		// Four lanes over a cleared floor: flat stone (z=1), a dirt-path seam
		// (z=3), a gentle down-slope (z=5) and a bottom-slab seam (z=6).
		// None of these may ever read as a parkour hop — the old block-Y
		// model misread sub-full floor tops (path 0.9375, slab 0.5) as +1
		// steps and fired a "gap jump (0 blocks)" on flat ground.
		clearArea(helper, 0, 6, 1, 6);
		for (int x = 0; x <= 5; x++) {
			helper.setBlock(new BlockPos(x, 0, 1), Blocks.STONE);
			helper.setBlock(new BlockPos(x, -1, 3), Blocks.STONE);
			helper.setBlock(new BlockPos(x, 0, 6), Blocks.STONE);
		}
		helper.setBlock(new BlockPos(0, 0, 3), Blocks.STONE);
		helper.setBlock(new BlockPos(1, 0, 3), Blocks.DIRT_PATH);
		for (int x = 2; x <= 5; x++) {
			helper.setBlock(new BlockPos(x, 0, 3), Blocks.STONE);
		}
		for (int x = 0; x <= 1; x++) {
			helper.setBlock(new BlockPos(x, 1, 5), Blocks.STONE);
		}
		for (int x = 2; x <= 5; x++) {
			helper.setBlock(new BlockPos(x, 0, 5), Blocks.STONE);
		}
		helper.setBlock(new BlockPos(1, 1, 6), Blocks.STONE_SLAB);

		Level level = helper.getLevel();

		HazardScanner.GapResult flat = HazardScanner.scanGap(level,
				helper.absolutePos(new BlockPos(1, 1, 1)), new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(!flat.jump(),
				Component.literal("flat ground must never hop, got " + flat));

		// Standing ON the path block (feet block IS solid there) — the exact
		// case the old feetY-1 model misread as a +1 step.
		HazardScanner.GapResult onPath = HazardScanner.scanGap(level,
				helper.absolutePos(new BlockPos(1, 0, 3)), new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(!onPath.jump(),
				Component.literal("a dirt-path seam must never hop, got " + onPath));

		HazardScanner.GapResult ontoPath = HazardScanner.scanGap(level,
				helper.absolutePos(new BlockPos(0, 1, 3)), new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(!ontoPath.jump(),
				Component.literal("approaching a path from full stone must never hop, got " + ontoPath));

		HazardScanner.GapResult downSlope = HazardScanner.scanGap(level,
				helper.absolutePos(new BlockPos(1, 2, 5)), new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(!downSlope.jump(),
				Component.literal("walking down a one-block slope must never hop, got " + downSlope));

		HazardScanner.GapResult offSlab = HazardScanner.scanGap(level,
				helper.absolutePos(new BlockPos(1, 1, 6)), new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(!offSlab.jump(),
				Component.literal("stepping off a slab must never hop, got " + offSlab));

		HazardScanner.GapResult ontoSlab = HazardScanner.scanGap(level,
				helper.absolutePos(new BlockPos(0, 1, 6)), new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(!ontoSlab.jump(),
				Component.literal("stepping onto a slab (rise 0.5) must never hop, got " + ontoSlab));

		// A genuine +1 ledge still hops — and reports as a step-up, not a gap.
		HazardScanner.GapResult upSlope = HazardScanner.scanGap(level,
				helper.absolutePos(new BlockPos(2, 1, 5)), new Vec3(-1.0, 0.0, 0.0));
		helper.assertTrue(upSlope.jump() && upSlope.isStepUp(),
				Component.literal("a genuine +1 ledge must still hop as a step-up, got " + upSlope));

		// The landing brake belongs to real gap jumps only.
		helper.assertTrue(!CompanionLocomotion.landingBrakeApplies(0),
				Component.literal("a0-block step-up hop must never brake on landing"));
		helper.assertTrue(CompanionLocomotion.landingBrakeApplies(1)
						&& CompanionLocomotion.landingBrakeApplies(3),
				Component.literal("real gaps of1-3 blocks keep the landing brake"));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void corridorGuardrailNeverFightsVelocity(GameTestHelper helper) {
		// One-block stone lane at z=4 between lava walls (z=3, z=5).
		clearArea(helper, 0, 5, 2, 6);
		for (int x = 0; x <= 5; x++) {
			helper.setBlock(new BlockPos(x, 0, 4), Blocks.STONE);
			helper.setBlock(new BlockPos(x, 0, 3), Blocks.LAVA);
			helper.setBlock(new BlockPos(x, 1, 3), Blocks.LAVA);
			helper.setBlock(new BlockPos(x, 0, 5), Blocks.LAVA);
			helper.setBlock(new BlockPos(x, 1, 5), Blocks.LAVA);
		}
		BlockPos feet = helper.absolutePos(new BlockPos(2, 1, 4));

		// Off-centre in both axes: the raw nudge has forward and lateral parts.
		Vec3 nudge = HazardScanner.corridorCenterNudge(helper.getLevel(),
				feet.getX() + 0.3, feet.getZ() + 0.7, feet);
		helper.assertTrue(nudge.lengthSqr() > 1.0E-8,
				Component.literal("expected a centre nudge while off-centre, got " + nudge));

		// Moving along the corridor (+X): alignment keeps ONLY its lateral
		// part — no thrust along the direction of travel (that forward
		// component is what drove the companion into corner lava on turns).
		Vec3 alongX = HazardScanner.perpToVelocity(nudge, 1.0, 0.0);
		helper.assertTrue(Math.abs(alongX.x) < 1.0E-9,
				Component.literal("centre alignment must not push along +X, got " + alongX));
		helper.assertTrue(Math.abs(alongX.z) > 1.0E-9
						&& Math.signum(alongX.z) == Math.signum(nudge.z),
				Component.literal("the lateral correction must survive unchanged, got " + alongX));

		// Diagonal velocity: the applied nudge must be perpendicular to it.
		Vec3 diagonal = HazardScanner.perpToVelocity(nudge, 1.0, 0.5);
		double alongTravel = diagonal.x * 1.0 + diagonal.z * 0.5;
		helper.assertTrue(Math.abs(alongTravel) < 1.0E-9,
				Component.literal("diagonal alignment must be perpendicular to travel, got " + diagonal));

		// Standing still keeps the full nudge so alignment can start motion.
		Vec3 idle = HazardScanner.perpToVelocity(nudge, 0.0, 0.0);
		helper.assertTrue(idle.equals(nudge),
				Component.literal("a stationary companion must keep the full nudge, got " + idle));

		// Inside the corridor the contact push is suppressed entirely —
		// falling through to it on turns used to fight the centreline nudge.
		helper.assertTrue(HazardScanner.hazardRepulsion(helper.getLevel(), feet,
				feet.getX() + 0.5, feet.getZ() + 0.5).lengthSqr() < 1.0E-8,
				Component.literal("no contact push may fire inside a hazard corridor"));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void diagonalLavaCornerPushesAway(GameTestHelper helper) {
		// Corner contact: clipping diagonally into a lava block puts the
		// companion's centre 0.3 blocks inside BOTH of the block's faces —
		// the Chebyshev distance (0.3) counts as contact while the hypotenuse
		// (0.42) would not, so the shove must fire in both axes.
		clearArea(helper, 0, 5, 0, 5);
		for (int x = 0; x <= 4; x++) {
			for (int z = 0; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		helper.setBlock(new BlockPos(5, 0, 5), Blocks.LAVA);
		helper.setBlock(new BlockPos(5, 1, 5), Blocks.LAVA);

		BlockPos feet = helper.absolutePos(new BlockPos(4, 1, 4));
		Vec3 push = HazardScanner.hazardRepulsion(helper.getLevel(), feet,
				feet.getX() + 0.7, feet.getZ() + 0.7);
		helper.assertTrue(push.x < -1.0E-8 && push.z < -1.0E-8,
				Component.literal("corner clipping must push away in both axes, got " + push));
		// A whole block away (block centre) the push must stay silent — that
		// far range used to shove companions into corner lava on U-turns.
		helper.assertTrue(HazardScanner.hazardRepulsion(helper.getLevel(), feet,
				feet.getX() + 0.5, feet.getZ() + 0.5).lengthSqr() < 1.0E-8,
				Component.literal("the adjacent block's centre must not push"));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void threeBlockGapScansAndPlansWestbound(GameTestHelper helper) {
		// Two islands: west x=0..1, east x=5..6 (stone y=2, z=2..5) with a
		// three-block void between them. The gap lies WEST of the start, so
		// both the scanner heading and the planner offsets are negative — the
		// old planner only generated +X/+Z jump edges and reported
		// "no path to owner" for exactly this layout. The islands sit at y=2
		// (not y=0) so the four-deep floor scan over the void ends in cleared
		// air at y=-1 instead of hitting the natural underground below the
		// structure floor.
		clearArea(helper, 0, 7, 0, 7);
		for (int z = 2; z <= 5; z++) {
			for (int x = 0; x <= 1; x++) {
				helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
			}
			for (int x = 5; x <= 6; x++) {
				helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
			}
		}

		BlockPos feet = helper.absolutePos(new BlockPos(5, 3, 4));
		HazardScanner.GapResult gap = HazardScanner.scanGap(helper.getLevel(), feet, new Vec3(-1.0, 0.0, 0.0));
		helper.assertTrue(gap.jump(),
				Component.literal("a three-block gap to the west must be detected, got " + gap));
		helper.assertTrue(gap.gapLength() == 3,
				Component.literal("the gap must span three void columns, got " + gap.gapLength()));

		BlockPos start = helper.absolutePos(new BlockPos(5, 3, 4));
		BlockPos goal = helper.absolutePos(new BlockPos(0, 3, 4));
		List<ParkourPlanner.Step> steps = planRoute(helper, start, goal);
		helper.assertTrue(steps != null && !steps.isEmpty(),
				Component.literal("a westbound route across the gap must exist"));
		int jumps = 0;
		for (ParkourPlanner.Step step : steps) {
			if (step.jump()) {
				jumps++;
			}
		}
		helper.assertTrue(jumps >= 1,
				Component.literal("the westbound route must contain a jump edge, got " + jumps));
		helper.assertTrue(steps.get(steps.size() - 1).pos().equals(goal),
				Component.literal("final step should be the goal, got "
						+ steps.get(steps.size() - 1).pos()));

		// Launch speed scales with the gap: three blocks keep the 0.40 that
		// clears them through the 0.91 air drag, shorter gaps use less so
		// they stop on their landing instead of overshooting it.
		helper.assertTrue(CompanionLocomotion.jumpSpeedFor(1) == 0.24
						&& CompanionLocomotion.jumpSpeedFor(2) == 0.32
						&& CompanionLocomotion.jumpSpeedFor(3) == 0.40,
				Component.literal("gap launch speeds must be 0.24/0.32/0.40, got "
						+ CompanionLocomotion.jumpSpeedFor(1) + "/"
						+ CompanionLocomotion.jumpSpeedFor(2) + "/"
						+ CompanionLocomotion.jumpSpeedFor(3)));
		helper.assertTrue(CompanionLocomotion.JUMP_SPEED_STEP_UP == 0.22,
				Component.literal("step-up hops must launch at 0.22, got "
						+ CompanionLocomotion.JUMP_SPEED_STEP_UP));
		// Straight jumps span (gap+1), diagonal ones sqrt(2) x (gap+1).
		helper.assertTrue(CompanionLocomotion.estimateGapLength(2.0) == 1
						&& CompanionLocomotion.estimateGapLength(3.0) == 2
						&& CompanionLocomotion.estimateGapLength(4.0) == 3
						&& CompanionLocomotion.estimateGapLength(Math.sqrt(2.0)) == 1
						&& CompanionLocomotion.estimateGapLength(Math.sqrt(8.0)) == 2,
				Component.literal("centre-distance estimates must classify straight and diagonal jumps"));
		helper.succeed();
	}

	// ------------------------------------------------------------------
	// F8 review round 2: wall jump-loop guard, player-style auto-sneak
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 90)
	public void jumpLoopsBreakAgainstWalls(GameTestHelper helper) {
		// Two launches from the same block without any Y-progress mean the
		// companion is bouncing against an obstacle it cannot clear: the
		// wall-loop guard must arm the long cooldown and drop the route so
		// vanilla pathing gets a turn instead of looping forever.
		clearArea(helper, 0, 7, 0, 7);
		for (int x = 0; x <= 7; x++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, new BlockPos(2, 1, 4));
		BlockPos goal = helper.absolutePos(new BlockPos(6, 1, 4));
		companion.setParkourRoute(new ParkourRoute(goal,
				List.of(new ParkourPlanner.Step(helper.absolutePos(new BlockPos(3, 1, 4)), true)), 0));
		helper.assertTrue(companion.getParkourRoute() != null,
				Component.literal("the test route must be armed before the loop guard fires"));

		// Vertical heading: both launches leave from the same block at the
		// same height, so the guard sees two jumps with no Y-progress.
		Vec3 vertical = new Vec3(0.0, 0.0, 0.0);
		companion.launchParkourJump(vertical, 1);
		companion.launchParkourJump(vertical, 1);
		helper.assertTrue(companion.getParkourRoute() == null,
				Component.literal("a second stuck jump must invalidate the parkour route"));
		helper.assertTrue(!companion.canLaunchParkour(),
				Component.literal("the wall-loop guard must arm immediately"));

		// The normal launch cooldown is 16 ticks; at +20 only the 40-tick
		// guard variant can still be blocking the companion.
		helper.runAfterDelay(20, () -> helper.assertTrue(!companion.canLaunchParkour(),
				Component.literal("the guard cooldown must outlast the normal 16-tick one")));
		helper.runAfterDelay(60, () -> {
			helper.assertTrue(companion.canLaunchParkour(),
					Component.literal("the 40-tick cooldown must expire so the companion moves on"));
			helper.succeed();
		});
	}

	@GameTest(maxTicks = 60)
	public void autoSneakOnHazardEdgesAndBridges(GameTestHelper helper) {
		// Player-style auto-sneak: crouch while hugging a hazard edge or
		// crossing a one-block bridge, stand again once safely away.
		clearArea(helper, 0, 7, 0, 7);
		for (int x = 0; x <= 7; x++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		// Narrow bridge: one-block stone strip one block UP at z=6 with air
		// on both sides — three clear levels beside the path (y1, y0, y-1)
		// keep the void check inside the cleared region, so isNarrowPath
		// sees drops beside the path instead of the natural underground.
		for (int x = 0; x <= 7; x++) {
			helper.setBlock(new BlockPos(x, 1, 6), Blocks.STONE);
			helper.setBlock(new BlockPos(x, 0, 5), Blocks.AIR);
			helper.setBlock(new BlockPos(x, 0, 7), Blocks.AIR);
		}
		// Hazard edge: lava one block from the spawn point (inside the
		// 1.2-block buffer) at the other end of the structure.
		helper.setBlock(new BlockPos(2, 0, 4), Blocks.LAVA);
		helper.setBlock(new BlockPos(2, 1, 4), Blocks.LAVA);

		CompanionEntity edgeCompanion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, new BlockPos(1, 1, 4));
		CompanionEntity bridgeCompanion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, new BlockPos(4, 2, 6));
		// Face and drift along the strip (+X): the narrow check needs a
		// heading whose perpendicular sides are the open drops at z=5/z=7.
		bridgeCompanion.setYRot(-90.0F);
		bridgeCompanion.setDeltaMovement(0.2, 0.0, 0.0);

		helper.runAfterDelay(5, () -> {
			helper.assertTrue(edgeCompanion.isShiftKeyDown()
							&& edgeCompanion.getPose() == Pose.CROUCHING,
					Component.literal("a hazard edge must trigger the auto-sneak"));
			helper.assertTrue(bridgeCompanion.isShiftKeyDown()
							&& bridgeCompanion.getPose() == Pose.CROUCHING,
					Component.literal("a narrow bridge must trigger the auto-sneak"));
			// Walk off the hazard edge: the companion must stand up again.
			BlockPos far = helper.absolutePos(new BlockPos(6, 1, 1));
			edgeCompanion.teleportTo(far.getX() + 0.5, far.getY(), far.getZ() + 0.5);
		});
		helper.runAfterDelay(15, () -> {
			helper.assertTrue(!edgeCompanion.isShiftKeyDown()
							&& edgeCompanion.getPose() == Pose.STANDING,
					Component.literal("off the edge the companion must stand up"));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// v1.05: diagonal +1 roof step-ups, 1-block hazard corridors,
	// grounded sit pose
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 60)
	public void diagonalStepUpReachesRaisedRoof(GameTestHelper helper) {
		// A one-block roof whose four orthogonal neighbours are full-height
		// walls: the ONLY way onto it is a diagonal +1 step-up hop. The
		// planner must generate span-1 jump edges for all 8 neighbours —
		// corner floors (staircase/roof surroundings) may not veto them.
		clearArea(helper, 0, 7, 0, 7);
		for (int x = 0; x <= 7; x++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		// Roof: floor one block up at (1, 1).
		helper.setBlock(new BlockPos(1, 1, 1), Blocks.STONE);
		// Full-height walls on all four orthogonal neighbours of the roof.
		int[] wallX = {1, 2, 1, 0};
		int[] wallZ = {2, 1, 0, 1};
		for (int i = 0; i < wallX.length; i++) {
			for (int y = 1; y <= 5; y++) {
				helper.setBlock(new BlockPos(wallX[i], y, wallZ[i]), Blocks.STONE);
			}
		}

		BlockPos start = helper.absolutePos(new BlockPos(3, 1, 3));
		BlockPos goal = helper.absolutePos(new BlockPos(1, 2, 1));
		List<ParkourPlanner.Step> steps = planRoute(helper, start, goal);
		helper.assertTrue(steps != null && !steps.isEmpty(),
				Component.literal("a diagonal +1 step-up route onto the roof must exist"));
		ParkourPlanner.Step last = steps.get(steps.size() - 1);
		helper.assertTrue(last.pos().equals(goal) && last.jump(),
				Component.literal("the final step must be the jump onto the roof, got " + last));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void oneBlockLavaCorridorRoutesThrough(GameTestHelper helper) {
		// A sealed 1-block corridor at z=4: lava walls on both sides plus
		// stone end caps. The corridor floors sit 0.5 from the lava faces —
		// the old isWithinHazardBuffer veto made the planner report "no
		// path" inside every hazard maze. Hazard blocks now act as walls
		// themselves; the corridor stays walkable at a cost penalty.
		clearArea(helper, 0, 7, 0, 7);
		for (int x = 0; x <= 7; x++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		for (int x = 0; x <= 7; x++) {
			helper.setBlock(new BlockPos(x, 0, 3), Blocks.LAVA);
			helper.setBlock(new BlockPos(x, 1, 3), Blocks.LAVA);
			helper.setBlock(new BlockPos(x, 0, 5), Blocks.LAVA);
			helper.setBlock(new BlockPos(x, 1, 5), Blocks.LAVA);
		}
		for (int y = 1; y <= 5; y++) {
			helper.setBlock(new BlockPos(0, y, 4), Blocks.STONE);
			helper.setBlock(new BlockPos(7, y, 4), Blocks.STONE);
		}

		BlockPos start = helper.absolutePos(new BlockPos(1, 1, 4));
		BlockPos goal = helper.absolutePos(new BlockPos(6, 1, 4));
		List<ParkourPlanner.Step> steps = planRoute(helper, start, goal);
		helper.assertTrue(steps != null && steps.size() == 5,
				Component.literal("the corridor must yield a five-step walk, got "
						+ (steps == null ? "null" : steps.toString())));
		for (ParkourPlanner.Step step : steps) {
			helper.assertTrue(step.pos().getZ() == goal.getZ() && !step.jump(),
					Component.literal("every step must walk the corridor floor, got " + step));
		}

		// Same layout with cactus walls: buffered hazards behave identically.
		for (int x = 0; x <= 7; x++) {
			helper.setBlock(new BlockPos(x, 0, 3), Blocks.CACTUS);
			helper.setBlock(new BlockPos(x, 1, 3), Blocks.CACTUS);
			helper.setBlock(new BlockPos(x, 0, 5), Blocks.CACTUS);
			helper.setBlock(new BlockPos(x, 1, 5), Blocks.CACTUS);
		}
		List<ParkourPlanner.Step> cactusSteps = planRoute(helper, start, goal);
		helper.assertTrue(cactusSteps != null && cactusSteps.size() == 5,
				Component.literal("the cactus corridor must also route, got "
						+ (cactusSteps == null ? "null" : cactusSteps.toString()
								+ " start=" + start.toShortString() + " goal=" + goal.toShortString())));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void seatedStateDropsSneakAndHoldsSittingPose(GameTestHelper helper) {
		// Grounded sit pose contract the seated model relies on: ordering a
		// sneaking companion to sit must clear the shift key (no stale crouch
		// bleeding into the seated pose) and hold Pose.SITTING.
		clearArea(helper, 0, 7, 0, 7);
		for (int x = 0; x <= 7; x++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		helper.setBlock(new BlockPos(2, 0, 4), Blocks.LAVA);
		helper.setBlock(new BlockPos(2, 1, 4), Blocks.LAVA);
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, new BlockPos(1, 1, 4));

		helper.runAfterDelay(5, () -> {
			helper.assertTrue(companion.isShiftKeyDown(),
					Component.literal("precondition: the hazard edge must trigger the auto-sneak"));
			companion.setOrderedToSit(true);
		});
		helper.runAfterDelay(10, () -> {
			helper.assertTrue(companion.isOrderedToSit() && companion.isSeated(),
					Component.literal("the companion must report seated"));
			helper.assertTrue(companion.getPose() == Pose.SITTING,
					Component.literal("the grounded sit pose must hold, got " + companion.getPose()));
			helper.assertTrue(!companion.isShiftKeyDown(),
					Component.literal("sitting must drop the auto-sneak shift key"));
			helper.succeed();
		});
	}

	@GameTest(maxTicks = 60)
	public void twoStageAscendingPlatformJump(GameTestHelper helper) {
		// Locomotion spec items 3+4: a +1 step-up hop onto a stepping block,
		// then a jump across a 1-block gap with +1 rise onto a 2-block
		// platform. The ground under the gap is a depression relative to the
		// stepping block, so the elevation-scoped floorless check must not
		// veto the second jump.
		clearArea(helper, 0, 7, 0, 7);
		for (int x = 0; x <= 7; x++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		helper.setBlock(new BlockPos(3, 1, 4), Blocks.STONE); // stepping block
		helper.setBlock(new BlockPos(5, 2, 4), Blocks.STONE); // platform
		helper.setBlock(new BlockPos(6, 2, 4), Blocks.STONE);

		BlockPos start = helper.absolutePos(new BlockPos(1, 1, 4));
		BlockPos goal = helper.absolutePos(new BlockPos(5, 3, 4));
		List<ParkourPlanner.Step> steps = planRoute(helper, start, goal);
		helper.assertTrue(steps != null && !steps.isEmpty(),
				Component.literal("the two-stage ascending course must be planned, got "
						+ (steps == null ? "null" : steps.toString())));
		ParkourPlanner.Step last = steps.get(steps.size() - 1);
		helper.assertTrue(last.pos().equals(goal),
				Component.literal("the final step must reach the platform goal, got " + last));
		int jumps = 0;
		boolean raisedJump = false;
		for (ParkourPlanner.Step step : steps) {
			if (step.jump()) {
				jumps++;
				// Spec: landing.getY() - startFeet.getY() >= 1 with the jump
				// landing on the platform level (the second stage).
				if (step.pos().getY() >= start.getY() + 1 && step.pos().getY() == goal.getY()) {
					raisedJump = true;
				}
			}
		}
		helper.assertTrue(jumps >= 2,
				Component.literal("the route needs the step-up hop plus the gap jump, got " + steps));
		helper.assertTrue(raisedJump,
				Component.literal("a jump must land on the raised platform, got " + steps));
		helper.assertTrue(CompanionLocomotion.ASCENDING_JUMP_POWER == 0.52
				&& CompanionLocomotion.MIN_ASCENDING_SPEED == 0.32,
				Component.literal("ascending launches must use 0.52 vertical / 0.32 horizontal"));
		helper.succeed();
	}
}
