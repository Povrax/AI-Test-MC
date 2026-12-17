package com.povrax.aicompanion.gametest;

import com.povrax.aicompanion.ai.combat.CombatTactics;
import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.ai.locomotion.HazardScanner;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.registry.ModEntities;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import net.fabricmc.fabric.api.gametest.v1.GameTest;

/**
 * Server-side game tests for the mechanics added in the "advanced locomotion
 * and tactical combat" pass: hazard scanning, safe-escape selection, gap
 * detection, narrow-bridge detection, combat decision math, arrow-dodge
 * vectors and the debug tracker ring buffer.
 */
public final class CompanionMechanicsGameTest {
	private static final BlockPos SPAWN_POS = new BlockPos(4, 1, 4);

	@GameTest(maxTicks = 60)
	public void hazardScannerDetectsLava(GameTestHelper helper) {
		BlockPos lavaPos = new BlockPos(6, 1, 4);
		helper.setBlock(lavaPos, Blocks.LAVA);

		BlockPos absoluteLava = helper.absolutePos(lavaPos);
		double score = HazardScanner.scoreArea(helper.getLevel(), absoluteLava, 1);
		helper.assertTrue(score >= 1.0,
				Component.literal("scoreArea should count nearby lava, got " + score));
		helper.assertTrue(HazardScanner.isHazardBlock(helper.getBlockState(lavaPos)),
				Component.literal("lava should classify as a hazard"));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void safestEscapeAvoidsLavaField(GameTestHelper helper) {
		// 9x9 stone floor at y=1; the western half (x in [-4,-1]) is replaced by lava.
		for (int x = -4; x <= 4; x++) {
			for (int z = -4; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
			}
		}
		for (int x = -4; x <= -1; x++) {
			for (int z = -4; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 1, z), Blocks.LAVA);
			}
		}

		BlockPos feet = helper.absolutePos(new BlockPos(0, 2, 0));
		// Threat comes from the west, so the flee direction is east — where the lava is not.
		Vec3 escape = HazardScanner.safestEscapeDir(helper.getLevel(), feet, new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(escape.x > 0.5,
				Component.literal("escape should head east away from the lava, got " + escape));

		double east = HazardScanner.scoreArea(helper.getLevel(), helper.absolutePos(new BlockPos(3, 2, 0)), 1);
		double west = HazardScanner.scoreArea(helper.getLevel(), helper.absolutePos(new BlockPos(-3, 2, 0)), 1);
		helper.assertTrue(east < west,
				Component.literal("east side should be safer: east=" + east + " west=" + west));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void gapScannerSeesTwoBlockGap(GameTestHelper helper) {
		// Stone walkway at y=2 with a two-block hole at x=1,2 (cleared down to y=-1,
		// below the world surface that sits right under the structure).
		for (int x = -2; x <= 6; x++) {
			helper.setBlock(new BlockPos(x, 2, 4), Blocks.STONE);
		}
		for (int x = 1; x <= 2; x++) {
			for (int y = -1; y <= 2; y++) {
				helper.setBlock(new BlockPos(x, y, 4), Blocks.AIR);
			}
		}

		BlockPos feetAtEdge = helper.absolutePos(new BlockPos(0, 3, 4));
		HazardScanner.GapResult gap = HazardScanner.scanGap(helper.getLevel(), feetAtEdge, new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(gap.jump(), Component.literal("should detect the gap, got " + gap));
		helper.assertTrue(gap.gapLength() == 2,
				Component.literal("gap length should be 2, got " + gap.gapLength()));

		BlockPos feetOnClearPath = helper.absolutePos(new BlockPos(4, 3, 4));
		HazardScanner.GapResult clear = HazardScanner.scanGap(helper.getLevel(), feetOnClearPath, new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(!clear.jump(),
				Component.literal("clear walkway should not request a jump, got " + clear));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void narrowBridgeDetected(GameTestHelper helper) {
		// One-block-wide stone bridge at y=2, open air (cleared) on both sides.
		for (int x = -1; x <= 7; x++) {
			helper.setBlock(new BlockPos(x, 2, 4), Blocks.STONE);
		}
		for (int x = -1; x <= 7; x++) {
			for (int z = 3; z <= 5; z++) {
				if (z == 4) {
					continue;
				}
				for (int y = 0; y <= 3; y++) {
					helper.setBlock(new BlockPos(x, y, z), Blocks.AIR);
				}
			}
		}

		BlockPos onBridge = helper.absolutePos(new BlockPos(3, 3, 4));
		helper.assertTrue(HazardScanner.isNarrowPath(helper.getLevel(), onBridge, new Vec3(1.0, 0.0, 0.0)),
				Component.literal("one-block bridge should be detected as narrow"));

		// Widen it: floor beside the path on both sides → no longer narrow.
		helper.setBlock(new BlockPos(3, 2, 3), Blocks.STONE);
		helper.setBlock(new BlockPos(3, 2, 5), Blocks.STONE);
		helper.assertTrue(!HazardScanner.isNarrowPath(helper.getLevel(), onBridge, new Vec3(1.0, 0.0, 0.0)),
				Component.literal("widened path should not be narrow"));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void combatTacticsChooseModes(GameTestHelper helper) {
		helper.assertTrue(CombatTactics.decide(0.30, 5.0, true) == CombatTactics.Mode.FLEE,
				Component.literal("low health should flee"));
		helper.assertTrue(CombatTactics.decide(0.90, 2.0, true) == CombatTactics.Mode.ATTACK,
				Component.literal("ready cooldown in range should attack"));
		helper.assertTrue(CombatTactics.decide(0.90, 5.0, true) == CombatTactics.Mode.APPROACH,
				Component.literal("ready cooldown out of range should approach"));
		helper.assertTrue(CombatTactics.decide(0.90, 2.0, false) == CombatTactics.Mode.KITE,
				Component.literal("cooldown running inside ring should kite"));
		helper.assertTrue(CombatTactics.decide(0.90, 5.0, false) == CombatTactics.Mode.STRAFE,
				Component.literal("cooldown running at range should strafe"));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void arrowDodgeVectorIsPerpendicular(GameTestHelper helper) {
		Vec3 arrowVelocity = new Vec3(1.0, 0.0, 0.0);

		// Arrow at the companion's back flying forward: incoming, dodge sideways.
		Vec3 dodge = CombatTactics.dodgeVector(arrowVelocity, new Vec3(6.0, 0.0, 0.0));
		helper.assertTrue(dodge.lengthSqr() > 0.01,
				Component.literal("incoming arrow should trigger a dodge"));
		helper.assertTrue(Math.abs(dodge.dot(arrowVelocity)) < 1.0E-6,
				Component.literal("dodge impulse should be perpendicular to the arrow"));

		// Arrow flying away: not a threat.
		Vec3 ignored = CombatTactics.dodgeVector(arrowVelocity, new Vec3(-6.0, 0.0, 0.0));
		helper.assertTrue(ignored.lengthSqr() == 0.0,
				Component.literal("outgoing arrow should be ignored"));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void debugTrackerKeepsDecisionHistory(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		CompanionDebugTracker tracker = companion.getDebugTracker();

		for (int i = 0; i < 80; i++) {
			tracker.record(i, "test", "unique decision " + i);
		}
		helper.assertTrue(tracker.size() == CompanionDebugTracker.HISTORY_LIMIT,
				Component.literal("history should cap at " + CompanionDebugTracker.HISTORY_LIMIT
						+ " entries, got " + tracker.size()));
		helper.assertTrue(tracker.tail(10).size() == 10,
				Component.literal("tail(10) should return ten entries"));

		tracker.setPhase("follow/sprint", 1.0, 64.0, 2.0);
		tracker.finalizeTick(companion);
		helper.assertTrue("follow/sprint".equals(tracker.getActiveGoal()),
				Component.literal("phase should become the active goal, got " + tracker.getActiveGoal()));

		String json = tracker.buildJson(companion);
		helper.assertTrue(json.contains("\"decisions\"") && json.contains("unique decision 79"),
				Component.literal("json dump should contain the decision history"));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void powderSnowIsBufferedAndRepelled(GameTestHelper helper) {
		// Powder snow must join the BUFFERED hazard set: only then do the
		// guardrail push, the1.2-block pathing buffer and corridor detection
		// keep the companion out of it (before, it classified as a hazard
		// for scoring but nothing physically avoided it — the companion sank).
		helper.setBlock(new BlockPos(6, 1, 4), Blocks.POWDER_SNOW);
		BlockState powder = helper.getBlockState(new BlockPos(6, 1, 4));
		helper.assertTrue(HazardScanner.isHazardBlock(powder),
				Component.literal("powder snow should classify as a hazard"));
		helper.assertTrue(HazardScanner.isBufferedHazardBlock(powder),
				Component.literal("powder snow must be buffered so movement avoids it"));

		BlockPos beside = helper.absolutePos(new BlockPos(5, 1, 4));
		helper.assertTrue(HazardScanner.isWithinHazardBuffer(helper.getLevel(), beside),
				Component.literal("standing one block from powder snow must be inside the buffer"));
		// Contact-only push: the adjacent block's centre stays silent, only
		// real contact (centre within 0.35 of the face) shoves away.
		helper.assertTrue(HazardScanner.hazardRepulsion(helper.getLevel(), beside,
				beside.getX() + 0.5, beside.getZ() + 0.5).lengthSqr() < 1.0E-8,
				Component.literal("the adjacent block's centre must not push"));
		Vec3 push = HazardScanner.hazardRepulsion(helper.getLevel(), beside,
				beside.getX() + 0.8, beside.getZ() + 0.5);
		helper.assertTrue(push.x < -1.0E-8,
				Component.literal("contact must push away from powder snow, got " + push));
		helper.succeed();
	}
}
