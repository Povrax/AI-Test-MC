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
import net.minecraft.world.phys.Vec3;

import net.fabricmc.fabric.api.gametest.v1.GameTest;

/**
 * Server-side game tests for the cookie-fetch command, the multi-hop 3D
 * parkour planner, landing physics (safe drops, water landings, landing
 * brake inputs), the hard hazard buffer, water assists and the vanilla player
 * speed caps.
 */
public final class CompanionParkourGameTest {
	private static final BlockPos SPAWN_POS = new BlockPos(4, 1, 4);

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
		// Two-gap course floating in isolation: platforms of stone at y=4
		// (feet y=5) spanning z=2..6, gaps at x=1..2 and x=6..7. Everything
		// below/around the course (y=1..3) is cleared so no template floor can
		// offer a walk-around or walk-under route — the planner must jump.
		for (int x = -3; x <= 12; x++) {
			for (int z = 0; z <= 8; z++) {
				for (int y = 1; y <= 3; y++) {
					helper.setBlock(new BlockPos(x, y, z), Blocks.AIR);
				}
			}
		}
		for (int x = -2; x <= 0; x++) {
			for (int z = 2; z <= 6; z++) {
				helper.setBlock(new BlockPos(x, 4, z), Blocks.STONE);
			}
		}
		for (int x = 3; x <= 5; x++) {
			for (int z = 2; z <= 6; z++) {
				helper.setBlock(new BlockPos(x, 4, z), Blocks.STONE);
			}
		}
		for (int x = 8; x <= 11; x++) {
			for (int z = 2; z <= 6; z++) {
				helper.setBlock(new BlockPos(x, 4, z), Blocks.STONE);
			}
		}
		for (int x : new int[] {1, 2, 6, 7}) {
			for (int z = 2; z <= 6; z++) {
				for (int y = 1; y <= 4; y++) {
					helper.setBlock(new BlockPos(x, y, z), Blocks.AIR);
				}
			}
		}

		BlockPos start = helper.absolutePos(new BlockPos(0, 5, 4));
		BlockPos goal = helper.absolutePos(new BlockPos(10, 5, 4));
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
		// Floating platform y=6 (feet y=7): x=0..10, z=2..6.
		for (int x = 0; x <= 10; x++) {
			for (int z = 2; z <= 6; z++) {
				helper.setBlock(new BlockPos(x, 6, z), Blocks.STONE);
			}
		}
		// Lava wall at x=5 over z=2..4, leaving the z=5..6 side open.
		for (int z = 2; z <= 4; z++) {
			helper.setBlock(new BlockPos(5, 6, z), Blocks.LAVA);
			helper.setBlock(new BlockPos(5, 7, z), Blocks.LAVA);
		}

		BlockPos start = helper.absolutePos(new BlockPos(0, 7, 4));
		BlockPos goal = helper.absolutePos(new BlockPos(9, 7, 4));
		List<ParkourPlanner.Step> openRoute = ParkourPlanner.plan(helper.getLevel(), start, goal, 24);
		helper.assertTrue(openRoute != null,
				Component.literal("an opening in the lava wall must stay routable"));
		for (ParkourPlanner.Step step : openRoute) {
			helper.assertTrue(!HazardScanner.isWithinHazardBuffer(helper.getLevel(), step.pos()),
					Component.literal("no route node may sit inside the hazard buffer, got "
							+ step.pos().toShortString()));
		}

		// Close the opening: the wall now spans the whole platform.
		for (int z = 5; z <= 6; z++) {
			helper.setBlock(new BlockPos(5, 6, z), Blocks.LAVA);
			helper.setBlock(new BlockPos(5, 7, z), Blocks.LAVA);
		}
		List<ParkourPlanner.Step> blockedRoute = ParkourPlanner.plan(helper.getLevel(), start, goal, 24);
		helper.assertTrue(blockedRoute == null,
				Component.literal("a full lava wall must yield no route, got " + blockedRoute));

		helper.assertTrue(HazardScanner.isWithinHazardBuffer(helper.getLevel(), helper.absolutePos(new BlockPos(4, 7, 4))),
				Component.literal("standing next to the wall must be inside the buffer"));
		helper.assertTrue(!HazardScanner.isWithinHazardBuffer(helper.getLevel(), helper.absolutePos(new BlockPos(2, 7, 4))),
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
		helper.setBlock(new BlockPos(0, 4, 4), Blocks.STONE);
		for (int x = 1; x <= 2; x++) {
			for (int y = 1; y <= 4; y++) {
				helper.setBlock(new BlockPos(x, y, 4), Blocks.AIR);
			}
		}
		for (int y = 2; y <= 4; y++) {
			helper.setBlock(new BlockPos(3, y, 4), Blocks.AIR);
		}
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
		helper.setBlock(new BlockPos(0, 4, 4), Blocks.STONE);
		for (int x = 1; x <= 4; x++) {
			for (int y = 1; y <= 4; y++) {
				helper.setBlock(new BlockPos(x, y, 4), Blocks.AIR);
			}
		}
		helper.setBlock(new BlockPos(3, 0, 4), Blocks.STONE);

		BlockPos feet = helper.absolutePos(new BlockPos(0, 5, 4));
		HazardScanner.GapResult gap = HazardScanner.scanGap(helper.getLevel(), feet, new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(!gap.jump(),
				Component.literal("a drop below the scan depth must not be jumped, got " + gap));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void landingInWaterIsAllowed(GameTestHelper helper) {
		// Lane at z=8: gap at x=1..2, water column at x=3 (surface at y=4,
		// one block below the feet level) — water forgives the depth.
		helper.setBlock(new BlockPos(0, 4, 8), Blocks.STONE);
		for (int x = 1; x <= 2; x++) {
			for (int y = 1; y <= 4; y++) {
				helper.setBlock(new BlockPos(x, y, 8), Blocks.AIR);
			}
		}
		for (int y = 1; y <= 4; y++) {
			helper.setBlock(new BlockPos(3, y, 8), Blocks.WATER);
		}

		BlockPos feet = helper.absolutePos(new BlockPos(0, 5, 8));
		HazardScanner.GapResult gap = HazardScanner.scanGap(helper.getLevel(), feet, new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(gap.jump(), Component.literal("landing in water should be allowed, got " + gap));
		helper.assertTrue(gap.landing().getY() == helper.absolutePos(new BlockPos(3, 5, 8)).getY(),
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
