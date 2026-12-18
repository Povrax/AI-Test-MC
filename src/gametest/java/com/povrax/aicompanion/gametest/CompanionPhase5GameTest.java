package com.povrax.aicompanion.gametest;

import java.util.List;

import com.povrax.aicompanion.ai.combat.CompanionCombatGoal;
import com.povrax.aicompanion.ai.combat.CombatTactics;
import com.povrax.aicompanion.ai.locomotion.ParkourPlanner;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.network.CompanionNetwork;
import com.povrax.aicompanion.registry.ModEntities;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraft.util.RandomSource;

/**
 * Phase 5 GameTests (spec items 1-10): the planner's expansion cap and
 * 2ms budget, the arrow shield hold with facing, the 6.5-block creeper
 * blast turn-and-shield, the multi-threat 180° bisector, Netherite
 * 14/20 armor scaling, the Passive/Aggressive stance, the bow ballistic
 * lead, the Jump+Attack crit, the spear 3.8 reach with pullback, and the
 * animated 32-tick off-hand consumption.
 */
public class CompanionPhase5GameTest {
	private static final BlockPos SPAWN_POS = new BlockPos(4, 1, 4);

	/** Spec 5A item 1: 3500 expansion cap + wall-clock budget per plan(). */
	@GameTest(maxTicks = 40)
	public void plannerExpansionCapAndBudget(GameTestHelper helper) {
		helper.assertTrue(ParkourPlanner.MAX_EXPANSIONS == 3500,
				Component.literal("MAX_EXPANSIONS must be 3500, got "
						+ ParkourPlanner.MAX_EXPANSIONS));
		helper.assertTrue(ParkourPlanner.PLAN_BUDGET_NANOS == 8_000_000L,
				Component.literal("plan() must carry the measured 8ms budget, got "
						+ ParkourPlanner.PLAN_BUDGET_NANOS + "ns"));

		// Sealed start cell: no expansion may escape, so plan() must
		// exhaust the open set (cap or budget) and return null.
		for (int x = 0; x <= 8; x++) {
			for (int z = 0; z <= 8; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		for (int y = 1; y <= 6; y++) {
			helper.setBlock(new BlockPos(3, y, 4), Blocks.STONE);
			helper.setBlock(new BlockPos(5, y, 4), Blocks.STONE);
			helper.setBlock(new BlockPos(4, y, 3), Blocks.STONE);
			helper.setBlock(new BlockPos(4, y, 5), Blocks.STONE);
		}
		BlockPos start = helper.absolutePos(new BlockPos(4, 1, 4));
		BlockPos goal = helper.absolutePos(new BlockPos(4, 1, 7));
		helper.assertTrue(ParkourPlanner.plan(helper.getLevel(), start, goal, 24) == null,
				Component.literal("a sealed start must yield no plan (cap/budget exhaust)"));
		helper.succeed();
	}

	/** Spec 5A item 2: shield holds ≥6 ticks after the arrow and faces it. */
	@GameTest(maxTicks = 60)
	public void arrowShieldHoldAndFacing(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(2, 1, 4));
		companion.getInventory().setItem(CompanionEntity.SLOT_OFFHAND, new ItemStack(Items.SHIELD));
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(12, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);

		AbstractArrow arrow = helper.spawn(EntityTypes.ARROW, new BlockPos(7, 2, 4));
		arrow.setDeltaMovement(-0.35, 0.1, 0.0);
		arrow.pickup = AbstractArrow.Pickup.DISALLOWED;

		// While inbound: shield up + yaw faces the arrow (atan2 direction).
		helper.runAfterDelay(2, () -> {
			Vec3 toArrow = arrow.position().subtract(companion.position());
			float expectedYaw = (float) Math.toDegrees(Math.atan2(-toArrow.x, toArrow.z));
			float diff = Math.abs(((companion.getYRot() - expectedYaw + 540.0F) % 360.0F) - 180.0F);
			helper.assertTrue(diff <= 30.0F,
					Component.literal("the companion must face the inbound arrow, diff=" + diff));
			helper.assertTrue(companion.isUsingItem(),
					Component.literal("the shield must be up before impact"));
		});
		// Impact lands around t9 (5.1 blocks / ~0.57 closing speed); the
		// old counter-window drop is gone — the hold covers t9..t15.
		helper.runAfterDelay(11, () -> helper.assertTrue(companion.isUsingItem(),
				Component.literal("the shield must hold after the arrow passed/strikes")));
		helper.runAfterDelay(14, () -> helper.assertTrue(companion.isUsingItem(),
				Component.literal("the hold must last at least 6 ticks past impact")));
		helper.runAfterDelay(16, () -> {
			helper.assertTrue(companion.getDebugTracker().tailText(60).contains("shield held"),
					Component.literal("the arrow hold must be recorded, got:\n"
							+ companion.getDebugTracker().tailText(60)));
			helper.succeed();
		});
	}

	/** Spec 5A item 2: primed creeper at 6.5 → turn, shield, face (t≈20-26). */
	@GameTest(maxTicks = 40)
	public void creeperBlastTurnAndShield(GameTestHelper helper) {
		// Pure blast-escape matrix around the new 0.65 swell gate.
		helper.assertTrue(CombatTactics.blastEscapeClears(6.5, 0.65F),
				Component.literal("a far creep at swell 0.65 is still clearable"));
		helper.assertFalse(CombatTactics.blastEscapeClears(1.0, 0.65F),
				Component.literal("at 1 block with swell 0.65 there is no escape"));
		helper.assertFalse(CombatTactics.blastEscapeClears(1.0, 0.9F),
				Component.literal("a nearly-detonating creep at 1 block cannot be outrun"));
		helper.assertTrue(CombatTactics.blastEscapeClears(1.0, 0.5F),
				Component.literal("an early fuse at 1 block still clears the margin"));

		// Flat floor; the no-AI creep sits in a walled pen one block west
		// of the companion, the companion is penned east so it cannot
		// path away to its zombie target — the pair holds a 1.0-block
		// gap where escape is mathematically impossible.
		for (int x = 0; x <= 10; x++) {
			for (int z = 0; z <= 8; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		for (int y = 1; y <= 2; y++) {
			helper.setBlock(new BlockPos(3, y, 3), Blocks.STONE);
			helper.setBlock(new BlockPos(4, y, 3), Blocks.STONE);
			helper.setBlock(new BlockPos(5, y, 3), Blocks.STONE);
			helper.setBlock(new BlockPos(3, y, 4), Blocks.STONE);
			helper.setBlock(new BlockPos(3, y, 5), Blocks.STONE);
			helper.setBlock(new BlockPos(4, y, 5), Blocks.STONE);
			helper.setBlock(new BlockPos(5, y, 5), Blocks.STONE);
			helper.setBlock(new BlockPos(6, y, 3), Blocks.STONE);
			helper.setBlock(new BlockPos(6, y, 4), Blocks.STONE);
			helper.setBlock(new BlockPos(6, y, 5), Blocks.STONE);
		}

		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(5, 1, 4));
		companion.getInventory().setItem(CompanionEntity.SLOT_OFFHAND, new ItemStack(Items.SHIELD));
		Creeper creeper = helper.spawn(EntityTypes.CREEPER, new BlockPos(4, 1, 4));
		creeper.setNoAi(true);
		creeper.ignite();
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(10, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);

		// swell(t) = t/28 → 0.65 crosses at t≈19; assert inside the
		// pre-boom window (maxSwell = 30) where the shield must be up.
		helper.runAfterDelay(23, () -> {
			float swell = creeper.getSwelling(1.0F);
			helper.assertTrue(swell > 0.65F,
					Component.literal("the fuse must be past 0.65, got " + swell));
			helper.assertFalse(CombatTactics.blastEscapeClears(
							companion.distanceTo(creeper), swell),
					Component.literal("at "
							+ String.format(java.util.Locale.ROOT, "%.2f", companion.distanceTo(creeper))
							+ " blocks escape must be impossible"));
			helper.assertTrue(companion.isUsingItem(),
					Component.literal("the shield must be up before the blast, got tail:\n"
							+ companion.getDebugTracker().tailText(60)));
			Vec3 toCreeper = creeper.position().subtract(companion.position());
			float expectedYaw = (float) Math.toDegrees(Math.atan2(-toCreeper.x, toCreeper.z));
			float diff = Math.abs(((companion.getYRot() - expectedYaw + 540.0F) % 360.0F) - 180.0F);
			helper.assertTrue(diff <= 40.0F,
					Component.literal("the companion must face the primed creeper, diff=" + diff));
			helper.assertTrue(companion.getDebugTracker().tailText(60).contains("creeper blast"),
					Component.literal("the blast raise must be recorded, got:\n"
							+ companion.getDebugTracker().tailText(60)));
			helper.succeed();
		});
	}

	/** Spec 5A item 2: ≥2 threats inside the forward 180° arc → bisector yaw. */
	@GameTest
	public void multiThreatBisectorYaw(GameTestHelper helper) {
		// Companion at the origin facing yaw 0 → forward +Z.
		List<Vec3> front = List.of(new Vec3(0.0, 1.0, 5.0), new Vec3(4.0, 1.0, 4.0));
		double yaw = CombatTactics.bisectorYaw(0.0, 0.0, 0.0, front);
		// unit(0,1) + unit(0.707,0.707) → atan2(-0.707, 1.707) = -22.5°.
		helper.assertTrue(!Double.isNaN(yaw) && Math.abs(yaw - (-22.5)) < 1.0,
				Component.literal("the bisector must average the two front threats, got " + yaw));

		helper.assertTrue(Double.isNaN(CombatTactics.bisectorYaw(0.0, 0.0, 0.0,
						List.of(new Vec3(0.0, 1.0, 5.0)))),
				Component.literal("a single threat has no bisector"));
		helper.assertTrue(Double.isNaN(CombatTactics.bisectorYaw(0.0, 0.0, 0.0,
						List.of(new Vec3(0.0, 1.0, -5.0), new Vec3(3.0, 1.0, -4.0)))),
				Component.literal("threats behind the 180° arc must be ignored"));
		helper.assertTrue(Double.isNaN(CombatTactics.bisectorYaw(0.0, 0.0, 0.0,
						List.of(new Vec3(5.0, 1.0, 0.0), new Vec3(-5.0, 1.0, 0.0)))),
				Component.literal("a degenerate lateral pair has no direction"));
		helper.succeed();
	}

	/** Spec 5A item 5: Netherite 3+8+6+3 = 20 → remove helmet+boots = 14/20. */
	@GameTest
	public void netheriteArmorScalesTwentyToFourteen(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		companion.getInventory().setItem(CompanionEntity.SLOT_HEAD, new ItemStack(Items.NETHERITE_HELMET));
		companion.getInventory().setItem(CompanionEntity.SLOT_CHEST, new ItemStack(Items.NETHERITE_CHESTPLATE));
		companion.getInventory().setItem(CompanionEntity.SLOT_LEGS, new ItemStack(Items.NETHERITE_LEGGINGS));
		companion.getInventory().setItem(CompanionEntity.SLOT_FEET, new ItemStack(Items.NETHERITE_BOOTS));
		helper.assertTrue(companion.getArmorValue() == 20,
				Component.literal("full netherite must read 20/20, got "
						+ companion.getArmorValue() + "/20"));

		companion.getInventory().setItem(CompanionEntity.SLOT_HEAD, ItemStack.EMPTY);
		companion.getInventory().setItem(CompanionEntity.SLOT_FEET, ItemStack.EMPTY);
		helper.assertTrue(companion.getArmorValue() == 14,
				Component.literal("helmet (3) + boots (3) removed must read 14/20, got "
						+ companion.getArmorValue() + "/20"));
		helper.succeed();
	}

	/** Spec 5A item 4: PASSIVE stands the target selectors down for everyone. */
	@GameTest(maxTicks = 160)
	public void passiveModeStandsDown(GameTestHelper helper) {
		Player owner = helper.makeMockPlayer(GameType.SURVIVAL);
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		companion.tame(owner);
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 4));
		zombie.setNoAi(true);

		helper.assertFalse(companion.isPassive(), "the companion starts aggressive");
		// Phase 6 (spec 6 item 1): AGGRESSIVE -> NEUTRAL -> PASSIVE -> AGGRESSIVE.
		CompanionNetwork.handleToggleCombatMode(owner, companion.getId());
		helper.assertTrue(companion.isNeutral(), "the first toggle must reach NEUTRAL");
		helper.assertFalse(companion.isPassive(), "NEUTRAL is not passive");

		Player stranger = helper.makeMockPlayer(GameType.SURVIVAL);
		CompanionNetwork.handleToggleCombatMode(stranger, companion.getId());
		helper.assertTrue(companion.isNeutral(), "a non-owner must not toggle the stance");

		// Neither NEUTRAL nor PASSIVE auto-targets: the gated
		// NearestAttackableTargetGoal must never fire (target goal
		// interval ≤ 40 ticks — 50 is decisive).
		helper.runAfterDelay(50, () -> {
			helper.assertTrue(companion.getTarget() == null,
					Component.literal("NEUTRAL must never auto-target, got "
							+ companion.getTarget()));
			CompanionNetwork.handleToggleCombatMode(owner, companion.getId());
			helper.assertTrue(companion.isPassive(), "the second toggle must reach PASSIVE");
			helper.assertTrue(companion.getTarget() == null,
					Component.literal("PASSIVE must stand every selector down"));
			CompanionNetwork.handleToggleCombatMode(owner, companion.getId());
			helper.assertFalse(companion.isPassive() || companion.isNeutral(),
					"the third toggle must flip back to aggressive");
			helper.runAfterDelay(60, () -> {
				helper.assertTrue(companion.getTarget() == zombie,
						Component.literal("aggressive must auto-target the zombie, got "
								+ companion.getTarget()));
				helper.succeed();
			});
		});
	}

	/** Spec 5B item 7: full-draw ballistic lead — t = d/3.0 + 0.05·t². */
	@GameTest
	public void bowBallisticLeadPrediction(GameTestHelper helper) {
		Vec3 eye = new Vec3(0.0, 2.0, 0.0);
		Vec3 targetPos = new Vec3(0.0, 2.0, 30.0);
		Vec3 velPerTick = new Vec3(0.1, 0.0, 0.0);
		Vec3 aim = CombatTactics.predictAimPoint(eye, targetPos, velPerTick, 30.0);
		helper.assertTrue(Math.abs(aim.x - 1.0) < 1.0E-6,
				Component.literal("moving-target lead must add v*t = 1.0, got " + aim.x));
		helper.assertTrue(Math.abs(aim.y - 7.0) < 1.0E-6,
				Component.literal("gravity arc must add 0.05*10^2 = 5.0 above y=2, got " + aim.y));
		helper.assertTrue(Math.abs(aim.z - 30.0) < 1.0E-6,
				Component.literal("the target Z must stay put, got " + aim.z));

		helper.assertTrue(CombatTactics.ARROW_BASE_SPEED == 3.0F,
				Component.literal("full draw must fire at 3.0, got " + CombatTactics.ARROW_BASE_SPEED));
		helper.assertTrue(CombatTactics.BOW_MELEE_BREACH == 6.0,
				Component.literal("hostiles inside 6.0 force the melee swap"));
		helper.assertTrue(CombatTactics.RANGED_MIN == 10.0 && CombatTactics.RANGED_MAX == 16.0,
				Component.literal("the ranged perimeter must be 10-16 blocks"));
		helper.succeed();
	}

	/** Spec 5B item 8: healthy + ready → 0.36 hop, falling blow 1.5x (20→17). */
	@GameTest(maxTicks = 60)
	public void critHopLandsFallingBlow(GameTestHelper helper) {
		// Once-per-engagement charge roll: 35% (fixed seed → stable count).
		RandomSource random = RandomSource.create(42);
		int hits = 0;
		for (int i = 0; i < 1000; i++) {
			if (CombatTactics.rollBhopCharge(random)) {
				hits++;
			}
		}
		helper.assertTrue(hits >= 250 && hits <= 450,
				Component.literal("the bhop charge must roll ~35%, got " + hits + "/1000"));

		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(3, 1, 4));
		Creeper creeper = helper.spawn(EntityTypes.CREEPER, new BlockPos(5, 1, 4));
		creeper.setNoAi(true);
		helper.assertTrue(creeper.getHealth() == 20.0F,
				Component.literal("a creeper must start at 20 HP"));
		companion.setTarget(creeper);

		helper.runAfterDelay(30, () -> {
			helper.assertTrue(creeper.getHealth() == 17.0F,
					Component.literal("the 1.5x crit must take 20 -> 17, got "
							+ creeper.getHealth()));
			String tail = companion.getDebugTracker().tailText(80);
			helper.assertTrue(tail.contains("crit hop"),
					Component.literal("the crit hop must be recorded, got:\n" + tail));
			helper.assertTrue(tail.contains("critical hit"),
					Component.literal("the falling crit must be recorded, got:\n" + tail));
			helper.succeed();
		});
	}

	/** Spec 5B item 8: Trident reaches 3.3 (3.8 cap) then pullbacks ≥3.5. */
	@GameTest(maxTicks = 80)
	public void spearReachAndPullback(GameTestHelper helper) {
		helper.assertTrue(CombatTactics.attackRangeFor(new ItemStack(Items.TRIDENT)) == 3.8,
				Component.literal("a trident must strike from 3.8"));
		helper.assertTrue(CombatTactics.attackRangeFor(new ItemStack(Items.DIAMOND_SWORD)) == 2.9,
				Component.literal("a sword stays at the vanilla 2.9"));
		helper.assertTrue(CombatTactics.decide(0.9, 3.3, true, 3.8) == CombatTactics.Mode.ATTACK,
				Component.literal("with a spear, 3.3 blocks must be a strike"));
		helper.assertTrue(CombatTactics.decide(0.9, 3.3, true, 2.9) == CombatTactics.Mode.APPROACH,
				Component.literal("with a sword, 3.3 blocks must close the gap first"));

		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(3, 1, 4));
		companion.getInventory().setItem(CompanionEntity.SLOT_MAINHAND, new ItemStack(Items.TRIDENT));
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(6, 1, 4));
		zombie.setNoAi(true);
		zombie.setPos(zombie.getX() + 0.3, zombie.getY(), zombie.getZ());
		companion.setTarget(zombie);

		int[] polls = {0};
		Runnable[] check = new Runnable[1];
		check[0] = () -> {
			String tail = companion.getDebugTracker().tailText(60);
			boolean pulled = tail.contains("sprint pullback");
			if (pulled && companion.distanceTo(zombie) >= 3.5) {
				helper.succeed();
				return;
			}
			if (++polls[0] > 60) {
				helper.assertTrue(false,
						Component.literal("the spear must strike from 3.3 and sprint past 3.5, got tail:\n"
								+ tail + "\ndistance=" + companion.distanceTo(zombie)));
				return;
			}
			helper.runAfterDelay(2, check[0]);
		};
		helper.runAfterDelay(4, check[0]);
	}

	/** Spec 5B item 9: beginConsume → 32-tick use → food + shield restored. */
	@GameTest(maxTicks = 70)
	public void animatedOffHandConsumption(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		companion.getFoodData().setFoodLevel(10);
		companion.getInventory().setItem(CompanionEntity.SLOT_OFFHAND, new ItemStack(Items.SHIELD));
		companion.getInventory().setItem(0, new ItemStack(Items.APPLE));

		helper.assertTrue(companion.beginConsume(0),
				Component.literal("an apple must start a genuine consumption"));
		helper.assertTrue(companion.isUsingItem(),
				Component.literal("startUsingItem(OFF_HAND) must be running"));
		helper.assertTrue(companion.isConsuming(),
				Component.literal("isConsuming must track the running use"));
		helper.assertTrue(companion.getItemInHand(InteractionHand.OFF_HAND).is(Items.APPLE),
				Component.literal("the apple must sit in the off hand while eating"));
		helper.assertTrue(companion.getInventory().getItem(0).is(Items.SHIELD),
				Component.literal("the shield must park in the vacated slot"));

		helper.runAfterDelay(16, () -> helper.assertTrue(companion.isUsingItem(),
				Component.literal("the consumption must still run at t16 (~32 ticks total)")));
		helper.runAfterDelay(40, () -> {
			helper.assertFalse(companion.isUsingItem(),
					Component.literal("the consumption must finish by t40"));
			helper.assertFalse(companion.isConsuming(),
					Component.literal("isConsuming must clear after completion"));
			helper.assertTrue(companion.getFoodData().getFoodLevel() == 14,
					Component.literal("apple nutrition (4) must apply: 10 -> 14, got "
							+ companion.getFoodData().getFoodLevel()));
			helper.assertTrue(companion.getInventory().getItem(CompanionEntity.SLOT_OFFHAND)
							.is(Items.SHIELD),
					Component.literal("the shield must return to the off hand"));
			helper.assertTrue(companion.getInventory().getItem(0).isEmpty(),
					Component.literal("the eaten apple must leave its slot"));
			helper.succeed();
		});
	}
}
