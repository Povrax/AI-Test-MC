package com.povrax.aicompanion.gametest;

import com.povrax.aicompanion.entity.CompanionEmote;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.entity.CompanionPersonality;
import com.povrax.aicompanion.registry.ModEntities;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Pose;

import net.fabricmc.fabric.api.gametest.v1.GameTest;

/**
 * Server-side game tests for the companion entity. They deliberately avoid
 * mock players (which cannot drive Fabric networking) and only exercise entity
 * state the server owns: spawning, personality, emotes and the sit pose.
 */
public final class CompanionGameTest {
	private static final BlockPos SPAWN_POS = new BlockPos(4, 1, 4);

	@GameTest(maxTicks = 60)
	public void spawnsAliveAtFullHealth(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);

		helper.assertTrue(companion.isAlive(), Component.literal("companion should spawn alive"));
		helper.assertTrue(companion.getPersonality() != null, Component.literal("personality should resolve"));
		helper.assertTrue(companion.getMaxHealth() == 24.0F, Component.literal("max health should be 24"));
		helper.assertTrue(companion.getHealth() == companion.getMaxHealth(),
				Component.literal("companion should spawn at full health"));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void unifiedCompanionIdentity(GameTestHelper helper) {
		// Unified companion spawning (spec 3B item 1): no GRUMPY / CALM /
		// PLUCKY variants — every spawn shares the single CHEERFUL identity
		// and legacy variant names no longer resolve.
		for (BlockPos pos : new BlockPos[] {new BlockPos(2, 1, 2), SPAWN_POS, new BlockPos(6, 1, 6)}) {
			CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, pos);
			helper.assertTrue(companion.getPersonality() == CompanionPersonality.CHEERFUL,
					Component.literal("every spawn must be the unified CHEERFUL identity, got "
							+ companion.getPersonality()));
		}
		helper.assertTrue(CompanionPersonality.values().length == 1,
				Component.literal("only the single unified identity should remain, got "
						+ CompanionPersonality.values().length));
		helper.assertTrue(CompanionPersonality.byName("grumpy") == null
						&& CompanionPersonality.byName("calm") == null
						&& CompanionPersonality.byName("plucky") == null,
				Component.literal("legacy variant names must not resolve"));
		helper.succeed();
	}

	@GameTest(maxTicks = 120)
	public void emotePlaysThenExpires(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);

		companion.playEmote(CompanionEmote.WAVE);
		helper.assertTrue(companion.getEmote() == CompanionEmote.WAVE, Component.literal("emote should be set"));
		helper.assertTrue(companion.isEmoting(), Component.literal("companion should be emoting"));
		helper.assertTrue(companion.getEmoteTicks() > 0, Component.literal("emote countdown should run"));

		helper.runAfterDelay(60, () -> {
			helper.assertTrue(companion.getEmote() == CompanionEmote.NONE,
					Component.literal("emote should expire after its duration"));
			helper.assertTrue(!companion.isEmoting(), Component.literal("companion should stop emoting"));
			helper.succeed();
		});
	}

	@GameTest(maxTicks = 60)
	public void sitOrderAppliesSittingPose(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);

		companion.setOrderedToSit(true);
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(companion.isSeated(), Component.literal("companion should report seated"));
			helper.assertTrue(companion.getPose() == Pose.SITTING,
					Component.literal("sitting order should apply the sitting pose"));
			helper.succeed();
		});
	}

	@GameTest(maxTicks = 60)
	public void standingUpStopsSitEmote(GameTestHelper helper) {
		// Strict sit lifecycle (locomotion spec item 2): standing up must
		// cancel a running SIT_DOWN emote immediately, and isSeated() must
		// report only the sit ORDER (a lingering SITTING pose never counts).
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		companion.setOrderedToSit(true);
		companion.playEmote(CompanionEmote.SIT_DOWN);
		helper.assertTrue(companion.getEmote() == CompanionEmote.SIT_DOWN,
				Component.literal("precondition: SIT_DOWN must be running"));
		helper.assertTrue(companion.isSeated(),
				Component.literal("precondition: the ordered companion must report seated"));

		companion.setOrderedToSit(false);
		helper.assertTrue(companion.getEmote() == CompanionEmote.NONE,
				Component.literal("standing up must stop SIT_DOWN immediately"));
		helper.assertTrue(!companion.isEmoting(),
				Component.literal("no emote may survive the stand-up order"));
		helper.assertTrue(!companion.isSeated(),
				Component.literal("isSeated must follow the sit order strictly"));
		helper.runAfterDelay(2, () -> {
			helper.assertTrue(companion.getEmote() == CompanionEmote.NONE,
					Component.literal("SIT_DOWN must not restart on the next tick"));
			helper.assertTrue(companion.getPose() != Pose.SITTING,
					Component.literal("the pose must revert to standing, got " + companion.getPose()));
			helper.succeed();
		});
	}
}
