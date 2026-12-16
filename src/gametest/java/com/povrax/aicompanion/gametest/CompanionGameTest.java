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
}
