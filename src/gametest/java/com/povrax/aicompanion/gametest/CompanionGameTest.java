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
	public void personalityRoundTrip(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);

		companion.setPersonality(CompanionPersonality.PLUCKY);
		helper.assertTrue(companion.getPersonality() == CompanionPersonality.PLUCKY,
				Component.literal("personality should round-trip"));
		helper.assertTrue(companion.getPersonality().favouriteEmote == CompanionEmote.EXCITED,
				Component.literal("plucky favourite emote should be excited"));

		companion.setPersonality(CompanionPersonality.GRUMPY);
		helper.assertTrue(companion.getPersonality() == CompanionPersonality.GRUMPY,
				Component.literal("personality should change"));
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
