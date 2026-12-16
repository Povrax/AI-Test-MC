package com.povrax.aicompanion.gametest;

import java.util.List;

import com.povrax.aicompanion.ai.combat.CompanionCombatGoal;
import com.povrax.aicompanion.ai.cookie.TestCookie;
import com.povrax.aicompanion.ai.follow.CompanionFollowGoal;
import com.povrax.aicompanion.ai.locomotion.HazardScanner;
import com.povrax.aicompanion.ai.locomotion.ParkourPlanner;
import com.povrax.aicompanion.ai.locomotion.WaterAssist;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.registry.ModEntities;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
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

		// A plain (non-glinted) cookie is never picked up.
		glinted.discard();
		ItemEntity plain = helper.spawn(EntityTypes.ITEM, new BlockPos(6, 1, 4));
		plain.setItem(new ItemStack(Items.COOKIE));
		helper.assertTrue(TestCookie.findNearby(helper.getLevel(), companion.blockPosition(), 32) == null,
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
		List<ParkourPlanner.Step> steps = ParkourPlanner.plan(helper.getLevel(), start, goal, 24);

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
		List<ParkourPlanner.Step> openRoute = ParkourPlanner.plan(helper.getLevel(), start, goal, 24);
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
		List<ParkourPlanner.Step> blockedRoute = ParkourPlanner.plan(helper.getLevel(), start, goal, 24);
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

	@GameTest(maxTicks = 60)
	public void speedCapsMatchVanillaPlayerPhysics(GameTestHelper helper) {
		helper.assertTrue(CompanionFollowGoal.SPRINT_SPEED == 1.3,
				Component.literal("follow sprint must cap at the vanilla1.3x, got "
						+ CompanionFollowGoal.SPRINT_SPEED));
		helper.assertTrue(CompanionFollowGoal.WALK_SPEED == 1.0,
				Component.literal("follow walk must stay at vanilla1.0x"));
		helper.assertTrue(CompanionCombatGoal.APPROACH_SPEED <= CompanionFollowGoal.SPRINT_SPEED
						&& CompanionCombatGoal.FLEE_SPEED <= CompanionFollowGoal.SPRINT_SPEED
						&& CompanionCombatGoal.RING_SPEED <= CompanionFollowGoal.WALK_SPEED,
				Component.literal("combat speeds must stay within the vanilla caps"));
		helper.assertTrue(HazardScanner.HAZARD_CLEARANCE == 1.2,
				Component.literal("hazard clearance must be the hard1.2-block buffer"));
		helper.succeed();
	}
}
