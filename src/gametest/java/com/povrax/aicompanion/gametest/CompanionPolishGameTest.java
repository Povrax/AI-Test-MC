package com.povrax.aicompanion.gametest;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enderman;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.item.component.ChargedProjectiles;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.ValueOutput;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import com.povrax.aicompanion.ai.combat.CompanionCombatGoal;
import com.povrax.aicompanion.ai.combat.CombatTactics;
import com.povrax.aicompanion.ai.cookie.TestCookie;
import com.povrax.aicompanion.ai.locomotion.CompanionLocomotion;
import com.povrax.aicompanion.ai.follow.CompanionFollowGoal;
import com.povrax.aicompanion.ai.locomotion.HazardScanner;
import com.povrax.aicompanion.ai.locomotion.ParkourPlanner;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.entity.CompanionPullPose;
import com.povrax.aicompanion.registry.ModEntities;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.List;

/**
 * Phase 6 polish — the ten mechanics recorded in the 20 in-game F8 test
 * videos (spec 1.21.4). One focused {@code @GameTest} per fix.
 */
public class CompanionPolishGameTest {
	private static final BlockPos SPAWN_POS = new BlockPos(4, 1, 4);

	// ------------------------------------------------------------------
	// Spec item 1: a dead companion must never delete its own loot
	// ------------------------------------------------------------------

	/** The corpse leaves the drop on the ground instead of consuming it. */
	@GameTest(maxTicks = 30)
	public void deadCompanionLeavesItsOwnLootOnTheGround(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		companion.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
		companion.hurt(helper.getLevel().damageSources().generic(), 1000.0F);
		companion.setHealth(0.0F);
		helper.assertFalse(companion.isAlive(),
				Component.literal("the companion must be dead for this test"));

		ItemEntity drop = helper.spawn(EntityTypes.ITEM, helper.absolutePos(SPAWN_POS).above());
		drop.setItem(new ItemStack(Items.IRON_INGOT));
		drop.setDeltaMovement(0.0, 0.0, 0.0);

		helper.runAfterDelay(10, () -> {
			helper.assertTrue(drop.isAlive(),
					Component.literal("a dying companion must not swallow its own loot"));
			helper.assertFalse(drop.isRemoved(),
					Component.literal("the dropped item must still exist, not be discarded"));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// Spec item 2: flushed sit pose + zero sliding
	// ------------------------------------------------------------------

	/** A seated companion stops dead — no X/Z drift, navigation idle. */
	@GameTest(maxTicks = 30)
	public void seatedCompanionNeverSlides(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		companion.setOrderedToSit(true);
		companion.setDeltaMovement(0.3D, 0.0D, 0.2D);

		helper.runAfterDelay(3, () -> {
			companion.setDeltaMovement(0.3D, 0.0D, 0.2D);
		});
		helper.runAfterDelay(6, () -> {
			Vec3 motion = companion.getDeltaMovement();
			helper.assertTrue(Math.abs(motion.x) < 1.0E-4,
					Component.literal("a seated companion must keep zero X drift, got "
							+ motion.x));
			helper.assertTrue(Math.abs(motion.z) < 1.0E-4,
					Component.literal("a seated companion must keep zero Z drift, got "
							+ motion.z));
			helper.assertTrue(companion.getNavigation().isDone(),
					Component.literal("a seated companion must not be navigating"));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// Spec item 3: continuous sprint-jump chaining
	// ------------------------------------------------------------------

	/** 0.42 Y + 0.375 forward (round-3 spec item 8 band), plus the ceiling constants. */
	@GameTest(maxTicks = 60)
	public void sprintJumpUsesVanillaShapeAndSkipsTheCeiling(GameTestHelper helper) {
		helper.assertTrue(CombatTactics.BHOP_DISTANCE == 4.5,
				Component.literal("the follow bhop threshold must be 4.5 blocks, got "
						+ CombatTactics.BHOP_DISTANCE));
		helper.assertTrue(Math.abs(CompanionLocomotion.BHOP_FORWARD_SPEED - 0.375D) < 1.0E-9,
				Component.literal("the sprint-jump forward speed must sit in the 0.36-0.39 band at 0.375, got "
						+ CompanionLocomotion.BHOP_FORWARD_SPEED));
		helper.assertTrue(Math.abs(CompanionLocomotion.HEAD_HIT_MAX_SPEED - 0.462D) < 1.0E-9,
				Component.literal("the ceiling chain-bhop speed must be 0.462, got "
						+ CompanionLocomotion.HEAD_HIT_MAX_SPEED));

		// Lay the floor the body and the landing cell stand on first —
		// without it the spawn point is a hole and the launch never gets
		// a grounded body to work with.
		for (int x = 3; x <= 6; x++) {
			for (int z = 3; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);

		// A deliberate jump is never throttled by the speed clamp.
		helper.assertTrue(Math.abs(CompanionLocomotion.jumpSpeedFor(2, 2.0D) - 0.32D) < 1.0E-9,
				Component.literal("a straight 2-block gap keeps its base 0.32, got "
						+ CompanionLocomotion.jumpSpeedFor(2, 2.0D)));

		// Follow chains its sprint-jumps from 5.0 blocks out (spec item 3).
		helper.assertTrue(CompanionFollowGoal.BHOP_CHASE_DISTANCE == 5.0,
				Component.literal("the follow bhop chase gate must be 5.0 blocks, got "
						+ CompanionFollowGoal.BHOP_CHASE_DISTANCE));

		// The launch itself needs a grounded body and a heading — both only
		// exist a few ticks after the spawn, never on tick 0. Retry until
		// the body has actually settled rather than guessing the tick.
		Runnable[] launch = new Runnable[1];
		final int[] attempt = {0};
		launch[0] = () -> {
			attempt[0]++;
			companion.setDeltaMovement(0.30D, 0.0D, 0.0D);
			// Round-2 spec item 4 gates the hop on a stable body yaw: the
			// launch direction here is +X, so face it before asking.
			companion.setYRot(-90.0F);
			if (!CompanionLocomotion.tryBhop(companion, 0.42D)) {
				if (attempt[0] < 8) {
					helper.runAfterDelay(5, launch[0]);
					return;
				}
				helper.assertTrue(false, Component.literal(
						"the companion never settled enough to sprint-jump (onGround="
								+ companion.onGround() + ", y=" + companion.getY()
								+ ", alive=" + companion.isAlive() + ")"));
				return;
			}
			Vec3 motion = companion.getDeltaMovement();
			helper.assertTrue(Math.abs(motion.y - 0.42D) < 1.0E-9,
					Component.literal("the bhop must launch at 0.42, got " + motion.y));
			helper.assertTrue(Math.hypot(motion.x, motion.z) >= 0.36D - 1.0E-6,
					Component.literal("the bhop must carry the full 0.36 forward, got "
							+ Math.hypot(motion.x, motion.z)));
			helper.assertTrue(companion.isBhopGraceActive(),
					Component.literal("every launch must open the 12-tick bhop grace window"));
			helper.succeed();
		};
		helper.runAfterDelay(5, launch[0]);
	}

	// ------------------------------------------------------------------
	// Spec item 4: full creeper defence + multi-arrow re-raise
	// ------------------------------------------------------------------

	/** A lit fuse forbids melee outright and holds the shield up. */
	@GameTest(maxTicks = 60)
	public void armedCreeperForbidsMeleeAndHoldsShield(GameTestHelper helper) {
		// Equip through the INVENTORY: setItemSlot(OFFHAND, ...) is wiped
		// by auto-equip's syncEquipmentFromInventory() on tick 10, which
		// leaves shieldHand() null and the fuse without a shield. Every
		// actor stays inside the 8x8 structure (x 0..7), and the check
		// runs at t25 — the ignited fuse detonates on t30.
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(0, 1, 4));
		companion.getInventory().setItem(CompanionEntity.SLOT_OFFHAND, new ItemStack(Items.SHIELD));
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);

		Creeper creeper = helper.spawn(EntityTypes.CREEPER, new BlockPos(4, 1, 4));
		creeper.setNoAi(true);
		creeper.ignite();

		helper.runAfterDelay(25, () -> {
			String tail = companion.getDebugTracker().tailText(400);
			helper.assertTrue(companion.isUsingItem(),
					Component.literal("the shield must be held while the fuse burns, tail:\n"
							+ tail));
			helper.assertFalse(tail.contains("struck "),
					Component.literal("melee is strictly forbidden against an armed creeper, "
							+ "tail:\n" + tail));
			helper.succeed();
		});
	}

	/** An inbound arrow re-raises the shield and holds it until it passes. */
	@GameTest(maxTicks = 40)
	public void inboundArrowRaisesAndHoldsTheShield(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(0, 1, 4));
		companion.getInventory().setItem(CompanionEntity.SLOT_OFFHAND, new ItemStack(Items.SHIELD));
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);

		// Round-2 spec item 6: the shield may only rise inside a 4-tick
		// arrow window. A volley from the far corner is ~9 ticks out at
		// t16, so nothing at all may be raised yet.
		helper.runAfterDelay(15, () -> {
			AbstractArrow far = helper.spawn(EntityTypes.ARROW, new BlockPos(7, 1, 4));
			far.shoot(-1.0D, 0.04D, 0.0D, 0.35F, 0.0F);
		});
		helper.runAfterDelay(16, () -> {
			String tail = companion.getDebugTracker().tailText(400);
			helper.assertFalse(companion.isUsingItem(),
					Component.literal("an arrow ~9 ticks out must not raise the shield, tail:\n" + tail));
			helper.assertFalse(tail.contains("arrow inbound"),
					Component.literal("no arrow-inbound record while the shot is still far, tail:\n" + tail));
		});

		// Round-2 spec item 6: a fresh arrow 1.5 blocks from the body
		// enters the 4-tick window on its very next tick.
		helper.runAfterDelay(18, () -> {
			double side = companion.getX() + 1.0D <= 7.4D ? 1.0D : -1.0D;
			AbstractArrow close = helper.spawn(EntityTypes.ARROW, new BlockPos(4, 1, 4));
			close.setPos(companion.getX() + side, companion.getY() + 0.3D, companion.getZ());
			close.shoot(-side, 0.04D, 0.0D, 0.35F, 0.0F);
		});

		helper.runAfterDelay(24, () -> {
			String tail = companion.getDebugTracker().tailText(400);
			helper.assertTrue(tail.contains("arrow inbound"),
					Component.literal("an arrow inside the 4-tick window must raise the shield, tail:\n" + tail));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// Spec item 5: multi-use potions/gapples + kiting while drinking
	// ------------------------------------------------------------------

	/** A second self-buff lands after the 60-tick cooldown instead of once. */
	@GameTest(maxTicks = 160)
	public void selfCareRepeatsOnSixtyTickCooldown(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(0, 1, 4));
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);

		ItemStack potion = new ItemStack(Items.POTION);
		potion.set(DataComponents.POTION_CONTENTS, new PotionContents(Potions.STRENGTH));
		companion.getInventory().setItem(0, potion);
		companion.getInventory().setItem(1, potion.copy());
		companion.getInventory().setItem(2, potion.copy());

		helper.runAfterDelay(120, () -> {
			String tail = companion.getDebugTracker().tailText(900);
			int drinks = tail.split("drinking strength", -1).length - 1;
			helper.assertTrue(drinks >= 2,
					Component.literal("strength must be drinkable twice inside 120 ticks "
							+ "(60-tick cooldown), only " + drinks + " drink(s), tail:\n"
							+ tail));
			helper.succeed();
		});
	}

	/** Eating must not freeze the companion — kiting keeps running. */
	@GameTest(maxTicks = 60)
	public void consumingCompanionKeepsKiting(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(14, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);
		companion.getInventory().setItem(0, new ItemStack(Items.COOKED_BEEF));

		final double[] origin = {0.0D, 0.0D};
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(companion.beginConsume(0),
					Component.literal("the companion must accept the food"));
			origin[0] = companion.getX();
			origin[1] = companion.getZ();
		});
		helper.runAfterDelay(32, () -> {
			helper.assertTrue(companion.isConsuming(),
					Component.literal("the 32-tick consume must still be running"));
			double moved = Math.hypot(companion.getX() - origin[0],
					companion.getZ() - origin[1]);
			helper.assertTrue(moved > 0.4D,
					Component.literal("a drinking companion must keep kiting through the "
							+ "consume, only moved " + moved));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// Spec item 6: never freeze when cornered
	// ------------------------------------------------------------------

	/** Walled in on every side, the companion keeps fighting instead of locking up. */
	@GameTest(maxTicks = 70)
	public void corneredCompanionKeepsFighting(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		// Seal a 3x3 stone pen around the spawn — every escape vector fails.
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				if (dx == 0 && dz == 0) {
					continue;
				}
				helper.setBlock(new BlockPos(4 + dx, 1, 4 + dz), Blocks.STONE);
				helper.setBlock(new BlockPos(4 + dx, 2, 4 + dz), Blocks.STONE);
			}
		}
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(4, 1, 9));
		zombie.setNoAi(true);
		companion.setTarget(zombie);
		companion.setHealth(3.0F);

		helper.runAfterDelay(50, () -> {
			String tail = companion.getDebugTracker().tailText(500);
			helper.assertTrue(tail.contains("cornered"),
					Component.literal("a sealed companion must recognise it is cornered, "
							+ "tail:\n" + tail));
			helper.assertTrue(tail.contains("still fighting")
							|| tail.contains("8-way breakout"),
					Component.literal("cornered means shielding and STILL FIGHTING (or an "
							+ "8-way breakout attempt), never a freeze, tail:\n" + tail));
			helper.succeed();
		});
	}

	/** Fast / teleporting targets force the wide 5.5-block kite ring. */
	@GameTest
	public void fastTargetForcesFiveAndAHalfKiteRing(GameTestHelper helper) {
		helper.assertTrue(CombatTactics.KITE_RING_FAST == 5.5,
				Component.literal("fast mobs must be kited at 5.5 blocks, got "
						+ CombatTactics.KITE_RING_FAST));
		helper.assertTrue(CombatTactics.KITE_RING_STANDARD == 3.8,
				Component.literal("the standard ring must stay 3.8, got "
						+ CombatTactics.KITE_RING_STANDARD));
		helper.succeed();
	}

	// ------------------------------------------------------------------
	// Spec item 7: hit-and-retreat crit spacing + trapdoor/slab awareness
	// ------------------------------------------------------------------

	/** The falling crit hop immediately backs off instead of trading in place. */
	@GameTest(maxTicks = 70)
	public void critStrikeAppliesSpacingImpulse(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(3, 1, 4));
		companion.getInventory().setItem(CompanionEntity.SLOT_MAINHAND,
				new ItemStack(Items.IRON_SWORD));
		Creeper creeper = helper.spawn(EntityTypes.CREEPER, new BlockPos(5, 1, 4));
		creeper.setNoAi(true);
		companion.setTarget(creeper);

		helper.runAfterDelay(45, () -> {
			String tail = companion.getDebugTracker().tailText(400);
			helper.assertTrue(tail.contains("hit-and-retreat spacing impulse"),
					Component.literal("a landing crit must apply the spacing impulse, "
							+ "tail:\n" + tail));
			helper.succeed();
		});
	}

	/** A monster under a trapdoor / behind a slab edge is still a valid target. */
	@GameTest(maxTicks = 50)
	public void monsterBehindTrapdoorIsStillTargeted(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(4, 1, 8));
		zombie.setNoAi(true);

		// A closed trapdoor over the zombie's head is exactly the terrain
		// edge that used to break line of sight forever.
		helper.setBlock(new BlockPos(4, 2, 8), Blocks.OAK_TRAPDOOR);

		companion.setTarget(zombie);
		helper.runAfterDelay(25, () -> {
			helper.assertTrue(companion.getTarget() == zombie,
					Component.literal("a monster behind a trapdoor edge must stay targeted, "
							+ "got " + companion.getTarget()));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// Spec item 8: third-person bow/crossbow pull poses + snappy fire
	// ------------------------------------------------------------------

	/** The renderer's pull-pose decision: bow draw, crossbow charge, loaded hold. */
	@GameTest
	public void pullPoseTracksBowAndCrossbowDraw(GameTestHelper helper) {
		ItemStack bow = new ItemStack(Items.BOW);
		ItemStack crossbow = new ItemStack(Items.CROSSBOW);
		ItemStack crossbowLoaded = new ItemStack(Items.CROSSBOW);
		crossbowLoaded.set(DataComponents.CHARGED_PROJECTILES,
				ChargedProjectiles.ofNonEmpty(List.of(new ItemStack(Items.ARROW))));
		ItemStack sword = new ItemStack(Items.IRON_SWORD);

		helper.assertTrue(CompanionPullPose.of(true, bow, sword)
						== CompanionPullPose.BOW,
				Component.literal("drawing a bow must read as BOW_AND_ARROW"));
		helper.assertTrue(CompanionPullPose.of(true, crossbow, crossbow)
						== CompanionPullPose.CROSSBOW_CHARGE,
				Component.literal("charging a crossbow must read as CROSSBOW_CHARGE"));
		helper.assertFalse(CompanionPullPose.of(true, crossbow, crossbow)
						== CompanionPullPose.CROSSBOW_HOLD,
				Component.literal("an uncharged crossbow is never CROSSBOW_HOLD"));
		helper.assertTrue(CompanionPullPose.of(true, crossbow, crossbowLoaded)
						== CompanionPullPose.CROSSBOW_HOLD,
				Component.literal("a fully charged crossbow must read as CROSSBOW_HOLD"));
		helper.assertTrue(CompanionPullPose.of(false, ItemStack.EMPTY, crossbowLoaded)
						== CompanionPullPose.CROSSBOW_HOLD,
				Component.literal("a loaded crossbow held at rest still reads as "
						+ "CROSSBOW_HOLD"));
		helper.assertTrue(CompanionPullPose.of(false, ItemStack.EMPTY, sword)
						== CompanionPullPose.NONE,
				Component.literal("an idle sword reads as no pull pose"));
		helper.succeed();
	}

	/** Three heights x three lateral offsets — the margin keeps one ray alive. */
	@GameTest
	public void lineOfFireSamplesTheWholeHitboxMargin(GameTestHelper helper) {
		Vec3 eye = new Vec3(2.0D, 2.62D, 4.5D);
		List<Vec3> points = CompanionCombatGoal.lineOfFirePoints(eye,
				12.0D, 1.0D, 4.5D, 1.8D);

		helper.assertTrue(points.size() == 9,
				Component.literal("the hitbox ray fan must be 3 heights x 3 offsets, got "
						+ points.size()));
		// The shot runs along +X, so the lateral margin is on Z.
		double minZ = Double.MAX_VALUE;
		double maxZ = -Double.MAX_VALUE;
		double minY = Double.MAX_VALUE;
		double maxY = -Double.MAX_VALUE;
		for (Vec3 point : points) {
			minZ = Math.min(minZ, point.z);
			maxZ = Math.max(maxZ, point.z);
			minY = Math.min(minY, point.y);
			maxY = Math.max(maxY, point.y);
		}
		helper.assertTrue(Math.abs((maxZ - minZ) - 0.9D) < 1.0E-6,
				Component.literal("the lateral margin must span 0.9 blocks, got "
						+ (maxZ - minZ)));
		helper.assertTrue(maxY - minY > 1.0D,
				Component.literal("the fan must span the full hitbox height, got "
						+ (maxY - minY)));
		helper.succeed();
	}

	// ------------------------------------------------------------------
	// Spec item 9: mace drop smash + trident retrieval
	// ------------------------------------------------------------------

	/** The smash window is capped at 3.8 blocks and spends the fall distance. */
	@GameTest(maxTicks = 90)
	public void maceDropSmashCapsReachAndSpendsTheFall(GameTestHelper helper) {
		helper.assertTrue(CompanionCombatGoal.MACE_DROP_SMASH_RANGE == 3.8,
				Component.literal("the mace smash reach must cap at 3.8, got "
						+ CompanionCombatGoal.MACE_DROP_SMASH_RANGE));

		CompanionEntity companion = helper.spawn(ModEntities.COMPANION,
				new BlockPos(6, 8, 4));
		companion.getInventory().setItem(CompanionEntity.SLOT_MAINHAND,
				new ItemStack(Items.MACE));
		// x=8 is outside the 8x8 structure — the target must sit under the
		// fall line, one block over, so the dive is inside the 3.8 smash band.
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);

		final boolean[] smashed = {false};
		for (int at = 15; at <= 80; at++) {
			helper.runAfterDelay(at, () -> {
				if (smashed[0]) {
					return;
				}
				String tail = companion.getDebugTracker().tailText(40);
				if (tail.contains("struck ") || tail.contains("critical hit")) {
					smashed[0] = true;
					helper.assertTrue(companion.fallDistance < 1.5F,
							Component.literal("the smash must spend the fall distance, got "
									+ companion.fallDistance));
				}
			});
		}
		helper.runAfterDelay(85, () -> {
			helper.assertTrue(smashed[0],
					Component.literal("a mace dropped onto a target below must smash, "
							+ "tail:\n" + companion.getDebugTracker().tailText(400)));
			helper.succeed();
		});
	}

	/** Any trident may be thrown at 6-20 blocks and is collected afterwards. */
	@GameTest(maxTicks = 60)
	public void unenchantedTridentIsThrownAndRetrievable(GameTestHelper helper) {
		// Both actors stay inside the 8x8 structure (x 0..7) — a spawn at
		// x=12 lands in a neighbouring test's area and the throw never
		// happens. Gap = 7 blocks, inside the 6-20 throw band.
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION,
				new BlockPos(0, 1, 4));
		companion.getInventory().setItem(CompanionEntity.SLOT_MAINHAND,
				new ItemStack(Items.TRIDENT));
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);

		helper.runAfterDelay(25, () -> {
			String tail = companion.getDebugTracker().tailText(400);
			helper.assertTrue(tail.contains("consumed — retrievable"),
					Component.literal("an unenchanted trident must be thrown with pickup "
							+ "ALLOWED, tail:\n" + tail));

			AABB box = helper.getBounds().inflate(6.0D);
			List<ThrownTrident> tridents = helper.getLevel()
					.getEntitiesOfClass(ThrownTrident.class, box);
			helper.assertFalse(tridents.isEmpty(),
					Component.literal("the thrown trident must still be in the world"));
			helper.assertTrue(tridents.get(0).pickup == AbstractArrow.Pickup.ALLOWED,
					Component.literal("an unenchanted trident must be pickable up, got "
							+ tridents.get(0).pickup));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// Spec item 10: safe elytra trail + diagonal parkour + landing precision
	// ------------------------------------------------------------------

	/** Diagonal jumps scale their horizontal speed up to the true hypot. */
	@GameTest
	public void diagonalJumpSpeedScalesToEuclideanDistance(GameTestHelper helper) {
		// Straight jump: no scaling, base speed only.
		helper.assertTrue(Math.abs(CompanionLocomotion.jumpSpeedFor(2, 2.0D) - 0.32D) < 1.0E-9,
				Component.literal("a straight 2-block jump keeps 0.32, got "
						+ CompanionLocomotion.jumpSpeedFor(2, 2.0D)));
		// 1x1 diagonal: hypot = sqrt(2) over gap 1 -> clamped up to the 0.34 floor.
		helper.assertTrue(Math.abs(CompanionLocomotion.jumpSpeedFor(1, Math.sqrt(2.0D)) - 0.34D) < 1.0E-9,
				Component.literal("a 1x1 diagonal must reach the 0.34 floor, got "
						+ CompanionLocomotion.jumpSpeedFor(1, Math.sqrt(2.0D))));
		// 2x2 diagonal: hypot = 2*sqrt(2) over gap 2 -> clamped down to 0.42.
		helper.assertTrue(Math.abs(CompanionLocomotion.jumpSpeedFor(2, 2.0D * Math.sqrt(2.0D)) - 0.42D) < 1.0E-9,
				Component.literal("a 2x2 diagonal must reach the 0.42 ceiling, got "
						+ CompanionLocomotion.jumpSpeedFor(2, 2.0D * Math.sqrt(2.0D))));
		helper.assertTrue(CompanionLocomotion.DIAGONAL_JUMP_SPEED_MIN == 0.34
						&& CompanionLocomotion.DIAGONAL_JUMP_SPEED_MAX == 0.42,
				Component.literal("the diagonal speed band must be 0.34-0.42"));
		helper.succeed();
	}

	/** Only the cells the diagonal actually crosses are floor-checked. */
	@GameTest
	public void diagonalTrajectorySkipsOffAxisCorners(GameTestHelper helper) {
		BlockPos from = new BlockPos(0, 5, 0);

		// 2x2 diagonal: t=0.25 and t=0.5 both round onto (1,1); t=0.75 is
		// the landing itself. Exactly ONE interior cell — the whole AABB
		// rectangle would have checked seven.
		List<BlockPos> cells = ParkourPlanner.diagonalTrajectoryCells(from, 2, 2);
		helper.assertTrue(cells.size() == 1 && cells.get(0).equals(new BlockPos(1, 5, 1)),
				Component.literal("a 2x2 diagonal must only check (1,5,1), got " + cells));

		// A 1x1 diagonal has no interior cell at all.
		helper.assertTrue(ParkourPlanner.diagonalTrajectoryCells(from, 1, 1).isEmpty(),
				Component.literal("a 1x1 diagonal has no interior cells to check"));

		// Straight (axis-aligned) jumps are not diagonals.
		helper.assertTrue(ParkourPlanner.diagonalTrajectoryCells(from, 3, 0).isEmpty(),
				Component.literal("an axis-aligned jump must not be treated as diagonal"));

		// A 2x1 diagonal samples two interior cells, still fewer than the
		// rectangle's four.
		List<BlockPos> shallow = ParkourPlanner.diagonalTrajectoryCells(from, 2, 1);
		helper.assertTrue(shallow.size() == 2,
				Component.literal("a 2x1 diagonal must check exactly 2 cells, got " + shallow));
		helper.succeed();
	}

	// ------------------------------------------------------------------
	// Round-2 spec items 1-10 (17-video F8 log report)
	// ------------------------------------------------------------------

	/** Item 1: right-click SIT, the GUI toggle still holds, FOLLOW stands. */
	@GameTest(maxTicks = 30)
	public void rightClickSitsAndToggleStanceStillWorks(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		companion.setOrderedToSit(true);
		helper.assertTrue(companion.getStance() == CompanionEntity.STANCE_SIT,
				Component.literal("a sit order must set the SIT stance, got "
						+ companion.getStance()));
		helper.assertTrue(companion.isOrderedToSit() && companion.isMovementLocked(),
				Component.literal("a seated companion must be movement-locked"));
		helper.assertFalse(companion.isStanceStay(),
				Component.literal("SIT must not be reported as the upright STAY hold"));

		// The GUI button reads "Stay" while seated and toggles to FOLLOW.
		companion.setStance(CompanionEntity.STANCE_FOLLOW);
		helper.assertFalse(companion.isOrderedToSit(),
				Component.literal("switching to FOLLOW must stand the companion up"));
		helper.assertTrue(companion.getStance() == CompanionEntity.STANCE_FOLLOW,
				Component.literal("the stance must be FOLLOW after standing up"));

		companion.setStance(CompanionEntity.STANCE_STAY);
		helper.assertTrue(companion.isStanceStay() && companion.isMovementLocked(),
				Component.literal("the upright STAY hold must lock movement again"));
		helper.succeed();
	}

	/** Item 1: a seated companion stands for a fight and re-sits afterwards. */
	@GameTest(maxTicks = 120)
	public void seatedCompanionStandsForThreatThenResits(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		companion.setCombatMode(CompanionEntity.COMBAT_MODE_NEUTRAL);
		companion.setOrderedToSit(true);
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 4));
		zombie.setNoAi(true);

		// NEUTRAL keeps a target it was actually struck by, so the hit is
		// what arms the threat — no reliance on the zombie's own AI.
		helper.runAfterDelay(4, () -> companion.hurt(
				helper.getLevel().damageSources().mobAttack(zombie), 2.0F));
		helper.runAfterDelay(10, () -> {
			helper.assertFalse(companion.isOrderedToSit(),
					Component.literal("a seated companion must stand up while a threat lives"));
			helper.assertTrue(companion.isTemporaryStandUp(),
					Component.literal("the sit order must be parked open, not thrown away"));
			helper.assertTrue(companion.getStance() == CompanionEntity.STANCE_SIT,
					Component.literal("the SIT stance must survive the temporary stand-up"));
			zombie.discard();
		});
		helper.runAfterDelay(70, () -> {
			helper.assertTrue(companion.isOrderedToSit(),
					Component.literal("the companion must re-sit 40 ticks after the threat clears"));
			helper.succeed();
		});
	}

	/** Item 1: NEUTRAL retaliates immediately from FOLLOW, STAY and SIT. */
	@GameTest(maxTicks = 40)
	public void neutralRetaliationWorksFromTheSitPose(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		companion.setCombatMode(CompanionEntity.COMBAT_MODE_NEUTRAL);
		companion.setOrderedToSit(true);
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 4));
		zombie.setNoAi(true);

		helper.runAfterDelay(4, () -> companion.hurt(
				helper.getLevel().damageSources().mobAttack(zombie), 2.0F));
		helper.runAfterDelay(12, () -> {
			helper.assertTrue(companion.getTarget() == zombie,
					Component.literal("NEUTRAL must lock onto the attacker from the sit pose"));
			helper.assertFalse(companion.isMovementLocked(),
					Component.literal("retaliation must release the hold so it can path"));
			helper.succeed();
		});
	}

	/** Item 2: a glinted TestCookie overrides STAY/SIT and then re-sits. */
	@GameTest(maxTicks = 90)
	public void glintedTestCookieOverridesSitAndStay(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		companion.setOrderedToSit(true);
		helper.assertTrue(companion.isMovementLocked(),
				Component.literal("the companion must start locked in the sit pose"));

		ItemEntity cookie = helper.spawn(EntityTypes.ITEM, new BlockPos(1, 1, 4));
		cookie.setItem(TestCookie.create());
		cookie.setDeltaMovement(0.0D, 0.0D, 0.0D);

		helper.runAfterDelay(12, () -> {
			helper.assertFalse(companion.isMovementLocked(),
					Component.literal("a glinted TestCookie must override the SIT hold"));
			helper.assertTrue(companion.getStance() == CompanionEntity.STANCE_SIT,
					Component.literal("the SIT stance itself must survive the fetch"));
		});
		helper.runAfterDelay(60, () -> {
			helper.assertFalse(cookie.isAlive(),
					Component.literal("the test cookie must have been collected"));
			helper.assertTrue(companion.isOrderedToSit(),
					Component.literal("the companion must re-sit once the cookie is collected"));
			helper.succeed();
		});
	}

	/** Item 3: no X-ray targeting through floors and ceilings. */
	@GameTest(maxTicks = 40)
	public void noTargetingThroughFloorsOrCeilings(GameTestHelper helper) {
		// A full 8x8 deck at y=4 splits the structure into two decks.
		for (int x = 0; x <= 7; x++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 4, z), Blocks.STONE);
			}
		}
		helper.setBlock(new BlockPos(1, 1, 4), Blocks.STONE);
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(0, 5, 4));
		companion.setOrderedToSit(true);
		Zombie far = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(0, 1, 4));
		far.setNoAi(true);
		Zombie near = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(1, 2, 4));
		near.setNoAi(true);

		helper.runAfterDelay(6, () -> {
			helper.assertFalse(companion.isViableTarget(far),
					Component.literal("a monster 4 blocks below a deck must not be targetable"));
			helper.assertTrue(companion.isViableTarget(near),
					Component.literal("a target inside the 3.5-block vertical band must be kept"));
			helper.succeed();
		});
	}

	/** Item 4: the bhop needs a stable body yaw and 5.5 blocks of runway. */
	@GameTest(maxTicks = 60)
	public void bhopNeedsStableYawAndRunway(GameTestHelper helper) {
		helper.assertTrue(CompanionLocomotion.BHOP_MAX_YAW_DELTA == 20.0F,
				Component.literal("the bhop yaw gate must be 20 degrees, got "
						+ CompanionLocomotion.BHOP_MAX_YAW_DELTA));
		helper.assertTrue(CompanionLocomotion.BHOP_MIN_DESTINATION_DISTANCE == 5.5D,
				Component.literal("the bhop runway must be 5.5 blocks, got "
						+ CompanionLocomotion.BHOP_MIN_DESTINATION_DISTANCE));
		for (int x = 3; x <= 6; x++) {
			for (int z = 3; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(3, 1, 4));

		Runnable[] probe = new Runnable[1];
		final int[] attempt = {0};
		probe[0] = () -> {
			attempt[0]++;
			// This probe measures the yaw/runway gates only — an acquired
			// neighbour target must never drag the low-ground ban in.
			companion.setTarget(null);
			if (!companion.onGround() || companion.getDeltaMovement().y > 0.01D) {
				if (attempt[0] < 8) {
					helper.runAfterDelay(5, probe[0]);
					return;
				}
				helper.assertTrue(false, Component.literal(
						"the companion never settled enough to probe the bhop gate"));
				return;
			}
			// Body swung 90 degrees away from the travel direction.
			companion.setDeltaMovement(0.30D, 0.0D, 0.0D);
			companion.setYRot(0.0F);
			helper.assertFalse(CompanionLocomotion.tryBhop(companion, 0.42D),
					Component.literal("a hop launched mid-turn must be refused"));
			helper.assertTrue(companion.onGround(),
					Component.literal("the refused hop must leave the companion grounded"));
			// Body lined up with the travel direction.
			companion.setDeltaMovement(0.30D, 0.0D, 0.0D);
			companion.setYRot(-90.0F);
			helper.assertTrue(CompanionLocomotion.tryBhop(companion, 0.42D),
					Component.literal("a hop with a stable body yaw must launch"));
			helper.succeed();
		};
		helper.runAfterDelay(5, probe[0]);
	}

	/** Item 5: a mob can actually finish a crossbow charge and fire. */
	@GameTest(maxTicks = 90)
	public void crossbowChargeFiresForAMob(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(0, 1, 0));
		companion.getInventory().setItem(CompanionEntity.SLOT_MAINHAND,
				new ItemStack(Items.CROSSBOW));
		companion.getInventory().setItem(0, new ItemStack(Items.ARROW, 8));
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 7));
		zombie.setNoAi(true);
		companion.setTarget(zombie);

		helper.runAfterDelay(40, () -> {
			String tail = companion.getDebugTracker().tailText(400);
			helper.assertTrue(tail.contains("charged shot released"),
					Component.literal("the crossbow must fire once charged, tail:\n" + tail));
			helper.succeed();
		});
	}

	/** Item 6: an Enderman inside 3.2 blocks gets the shield. */
	@GameTest(maxTicks = 50)
	public void endermanMeleeRaisesTheShieldAtCloseRange(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(0, 1, 4));
		companion.getInventory().setItem(CompanionEntity.SLOT_OFFHAND, new ItemStack(Items.SHIELD));
		Enderman enderman = helper.spawn(EntityTypes.ENDERMAN, new BlockPos(3, 1, 4));
		enderman.setNoAi(true);
		companion.setTarget(enderman);

		helper.runAfterDelay(30, () -> {
			String tail = companion.getDebugTracker().tailText(400);
			helper.assertTrue(companion.isUsingItem(),
					Component.literal("an Enderman at melee range must get the shield, tail:\n" + tail));
			helper.assertTrue(tail.contains("enderman melee"),
					Component.literal("the Enderman block must be recorded, tail:\n" + tail));
			helper.succeed();
		});
	}

	/** Item 7: an unarmed companion punches instead of strict-kiting. */
	@GameTest(maxTicks = 70)
	public void unarmedCompanionTradesBlowsInsteadOfKiting(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(0, 1, 4));
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);

		helper.runAfterDelay(40, () -> {
			String tail = companion.getDebugTracker().tailText(400);
			helper.assertFalse(tail.contains("strict kite"),
					Component.literal("an unarmed companion must not strict-kite, tail:\n" + tail));
			// Round-3 spec item 7: the dynamic strike clock (5 ticks for the
			// fist) plus the jump-reset crit hop mean the newest evidence of
			// closing in may be a crit or a landed struck instead of the
			// throttled approach/attack phase line.
			helper.assertTrue(tail.contains("approach") || tail.contains("attack")
							|| tail.contains("crit") || tail.contains("struck"),
					Component.literal("an unarmed companion must close in and fight, tail:\n" + tail));
			helper.succeed();
		});
	}

	/** Item 8: drinking a potion hands the glass bottle back. */
	@GameTest(maxTicks = 90)
	public void drinkingPotionReturnsGlassBottle(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		ItemStack potion = new ItemStack(Items.POTION);
		potion.set(DataComponents.POTION_CONTENTS, new PotionContents(Potions.STRENGTH));
		companion.getInventory().setItem(0, potion);
		helper.assertTrue(companion.beginConsume(0),
				Component.literal("the strength potion must be consumable"));

		// The 32-tick drink plus the store step is well inside 50 ticks,
		// but this suite runs 74 tests in one level — a stray neighbour
		// can stall the consume for a few ticks. Check once, then again
		// before the timeout rather than failing on the first miss.
		helper.runAfterDelay(50, () -> {
			if (hasGlassBottle(companion)) {
				helper.succeed();
				return;
			}
			helper.runAfterDelay(25, () -> {
				helper.assertTrue(hasGlassBottle(companion),
						Component.literal("a finished drink must leave a glass bottle behind"));
				helper.succeed();
			});
		});
	}

	private static boolean hasGlassBottle(CompanionEntity companion) {
		for (int slot = 0; slot < CompanionEntity.INVENTORY_SIZE; slot++) {
			if (companion.getInventory().getItem(slot).is(Items.GLASS_BOTTLE)) {
				return true;
			}
		}
		return false;
	}

	/** Item 9: scanGap sees the jump from one block behind the lip. */
	@GameTest(maxTicks = 30)
	public void scanGapSeesTheGapFromBehindTheLip(GameTestHelper helper) {
		// Platform x=0..2 at y=4 (top y=5), void x=3..5, landing x=6 —
		// all on z=4. The deck sits high enough that classifyColumn's
		// 4-block floor scan never reaches the structure's own y=0 floor,
		// so the gap columns report COLUMN_VOID without depending on what
		// exists below the structure. The structure ships its own
		// geometry, so the corridor is carved explicitly: air above the
		// deck, and every block from y=1 to y=5 removed in the gap.
		for (int x = 0; x <= 7; x++) {
			helper.setBlock(new BlockPos(x, 5, 4), Blocks.AIR);
			helper.setBlock(new BlockPos(x, 6, 4), Blocks.AIR);
		}
		for (int x = 0; x <= 2; x++) {
			helper.setBlock(new BlockPos(x, 4, 4), Blocks.STONE);
		}
		helper.setBlock(new BlockPos(6, 4, 4), Blocks.STONE);
		for (int x = 3; x <= 5; x++) {
			for (int y = 1; y <= 5; y++) {
				helper.setBlock(new BlockPos(x, y, 4), Blocks.AIR);
			}
		}

		// Standing on the SECOND-to-last platform block: the old scan
		// stopped at the solid block in front and missed the gap entirely.
		HazardScanner.GapResult fromBehind = HazardScanner.scanGap(
				helper.getLevel(), helper.absolutePos(new BlockPos(1, 5, 4)),
				new Vec3(1.0D, 0.0D, 0.0D));
		helper.assertTrue(fromBehind.jump(),
				Component.literal("a 3-block gap must be seen from behind the lip, got " + fromBehind));
		helper.assertTrue(fromBehind.gapLength() == 3,
				Component.literal("the gap must measure 3 blocks, got " + fromBehind.gapLength()));
		// scanGap returns ABSOLUTE positions — compare against the
		// absolute column, not the relative template coordinate.
		BlockPos expectedColumn = helper.absolutePos(new BlockPos(6, 0, 4));
		helper.assertTrue(fromBehind.landing().getX() == expectedColumn.getX()
				&& fromBehind.landing().getZ() == expectedColumn.getZ(),
				Component.literal("the landing column must be relative x=6 z=4, got "
						+ fromBehind.landing() + " (absolute column " + expectedColumn + ")"));

		// Flat ground is still not a jump.
		for (int x = 0; x <= 7; x++) {
			helper.setBlock(new BlockPos(x, 0, 1), Blocks.STONE);
		}
		HazardScanner.GapResult flat = HazardScanner.scanGap(
				helper.getLevel(), helper.absolutePos(new BlockPos(0, 1, 1)),
				new Vec3(1.0D, 0.0D, 0.0D));
		helper.assertFalse(flat.jump(),
				Component.literal("flat ground must never report a jump, got " + flat));
		helper.succeed();
	}

	/** Item 10: the glide may only steer inside its published clamps. */
	@GameTest(maxTicks = 40)
	public void elytraSteeringStaysInsideItsClamps(GameTestHelper helper) {
		helper.assertTrue(CompanionEntity.ELYTRA_MAX_YAW_PER_TICK == 10.0F,
				Component.literal("the glide yaw must be capped at 10 deg/tick, got "
						+ CompanionEntity.ELYTRA_MAX_YAW_PER_TICK));
		helper.assertTrue(CompanionEntity.ELYTRA_MAX_PITCH == 15.0F,
				Component.literal("the glide pitch band must be +/-15, got "
						+ CompanionEntity.ELYTRA_MAX_PITCH));
		helper.assertTrue(CompanionEntity.ELYTRA_FLARE_PITCH == -25.0F,
				Component.literal("the touchdown flare must be -25, got "
						+ CompanionEntity.ELYTRA_FLARE_PITCH));
		helper.assertTrue(CompanionEntity.ELYTRA_PRUNE_DISTANCE == 6.0D,
				Component.literal("breadcrumbs must prune inside 6 blocks, got "
						+ CompanionEntity.ELYTRA_PRUNE_DISTANCE));
		helper.assertTrue(CompanionEntity.ELYTRA_LOOKAHEAD_BLOCKS == 8.0D,
				Component.literal("the touchdown look-ahead must be 8 blocks, got "
						+ CompanionEntity.ELYTRA_LOOKAHEAD_BLOCKS));

		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		Player owner = helper.makeMockPlayer(GameType.SURVIVAL);
		try {
			// Round-3 split: the trail lives on CompanionElytraController now, so
			// reach it through the entity's controller field and keep the same
			// reflective clear/prune drive as before.
			Field controllerField = CompanionEntity.class.getDeclaredField("elytra");
			controllerField.setAccessible(true);
			Object controller = controllerField.get(companion);
			Field trailField = controller.getClass().getDeclaredField("elytraTrail");
			trailField.setAccessible(true);
			@SuppressWarnings("unchecked")
			ArrayDeque<Vec3> trail = (ArrayDeque<Vec3>) trailField.get(controller);
			trail.clear();
			Vec3 near = companion.position().add(1.0D, 0.0D, 0.0D);
			Vec3 away = companion.position().subtract(owner.position());
			if (away.lengthSqr() < 1.0E-4) {
				away = new Vec3(1.0D, 0.0D, 0.0D);
			}
			Vec3 far = owner.position().add(away.normalize().scale(30.0D));
			trail.addLast(near);
			trail.addLast(far);
			Method prune = controller.getClass().getDeclaredMethod(
					"pruneElytraTrail", LivingEntity.class);
			prune.setAccessible(true);
			prune.invoke(controller, owner);
			helper.assertTrue(trail.size() == 1,
					Component.literal("only the distant, still-relevant breadcrumb may survive, got "
							+ trail));
			helper.assertTrue(trail.peekFirst() != null
							&& trail.peekFirst().distanceTo(far) < 1.0E-3,
					Component.literal("the surviving breadcrumb must be the far one, got " + trail));
		} catch (ReflectiveOperationException error) {
			helper.assertTrue(false, Component.literal("breadcrumb reflection failed: " + error));
		}
		helper.succeed();
	}

	// ------------------------------------------------------------------
	// Round-3 spec items 1-8
	// ------------------------------------------------------------------

	/** Item 1: SIT -> FOLLOW -> STAY cycle, captions, locks, NBT persistence. */
	@GameTest(maxTicks = 40)
	public void stanceCycleSitsFollowStandsAndPersists(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);

		// The GUI button / ToggleFollowPayload cycle: SIT -> FOLLOW -> STAY.
		helper.assertTrue(CompanionEntity.nextStance(CompanionEntity.STANCE_SIT) == CompanionEntity.STANCE_FOLLOW,
				Component.literal("SIT must cycle to FOLLOW"));
		helper.assertTrue(CompanionEntity.nextStance(CompanionEntity.STANCE_FOLLOW) == CompanionEntity.STANCE_STAY,
				Component.literal("FOLLOW must cycle to STAY"));
		helper.assertTrue(CompanionEntity.nextStance(CompanionEntity.STANCE_STAY) == CompanionEntity.STANCE_SIT,
				Component.literal("STAY must cycle back to SIT"));
		helper.assertTrue("Sit".equals(CompanionEntity.stanceCaption(CompanionEntity.STANCE_SIT))
						&& "Follow".equals(CompanionEntity.stanceCaption(CompanionEntity.STANCE_FOLLOW))
						&& "Stand".equals(CompanionEntity.stanceCaption(CompanionEntity.STANCE_STAY)),
				Component.literal("the button captions must read Sit/Follow/Stand"));

		// SIT and STAY share the hard lock; FOLLOW releases it.
		companion.setOrderedToSit(true);
		helper.assertTrue(companion.getStance() == CompanionEntity.STANCE_SIT
						&& companion.isOrderedToSit() && companion.isMovementLocked(),
				Component.literal("SIT must hard-lock movement"));
		helper.assertFalse(companion.isStanceStay(),
				Component.literal("SIT is not the upright STAY hold"));
		companion.setStance(CompanionEntity.STANCE_FOLLOW);
		helper.assertFalse(companion.isMovementLocked(),
				Component.literal("FOLLOW must release the movement lock"));
		helper.assertFalse(companion.isOrderedToSit(),
				Component.literal("FOLLOW must stand the companion up"));
		companion.setStance(CompanionEntity.STANCE_STAY);
		helper.assertTrue(companion.isStanceStay() && companion.isMovementLocked(),
				Component.literal("STAY must hard-lock movement upright"));

		// Round-3 spec item 1: all four settings must land in the save data.
		companion.setCombatMode(CompanionEntity.COMBAT_MODE_NEUTRAL);
		companion.setAutoEquipEnabled(false);
		RecordingValueOutput output = new RecordingValueOutput();
		companion.save(output);
		helper.assertTrue(output.ints.get("MovementStance") != null
						&& output.ints.get("MovementStance") == CompanionEntity.STANCE_STAY,
				Component.literal("MovementStance must persist, got " + output.ints.get("MovementStance")));
		helper.assertTrue(output.ints.get("CombatMode") != null
						&& output.ints.get("CombatMode") == CompanionEntity.COMBAT_MODE_NEUTRAL,
				Component.literal("CombatMode must persist, got " + output.ints.get("CombatMode")));
		helper.assertTrue(output.booleans.containsKey("PickupEnabled")
						&& Boolean.FALSE.equals(output.booleans.get("AutoEquip")),
				Component.literal("PickupEnabled and AutoEquip must persist, got " + output.booleans));
		helper.succeed();
	}

	/**
	 * Item 2: the S-turn weave band and the 160-block trail awareness, plus
	 * the shared glide flag the wings render from (the seated wing mesh drop
	 * itself is client-render only).
	 */
	@GameTest(maxTicks = 40)
	public void seatedElytraDropsWithTheBackAndWeavesTheGlide(GameTestHelper helper) {
		helper.assertTrue(Math.abs(CompanionEntity.ELYTRA_WEAVE_AMPLITUDE - 22.0F) < 1.0E-6
						&& Math.abs(CompanionEntity.ELYTRA_WEAVE_BRAKE_PITCH - (-10.0F)) < 1.0E-6
						&& Math.abs(CompanionEntity.ELYTRA_WEAVE_DISTANCE - 10.0D) < 1.0E-6,
				Component.literal("the glide weave must be +-22 yaw / -10 pitch inside 10 blocks"));
		helper.assertTrue(Math.abs(CompanionEntity.ELYTRA_TRAIL_RANGE - 160.0D) < 1.0E-6,
				Component.literal("owner trail awareness must reach 160 blocks, got "
						+ CompanionEntity.ELYTRA_TRAIL_RANGE));

		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		CompanionPhase6GameTest.setGlideFlag(companion, true);
		helper.assertTrue(companion.isFallFlying(),
				Component.literal("the shared glide flag must drive isFallFlying"));
		CompanionPhase6GameTest.setGlideFlag(companion, false);
		helper.assertFalse(companion.isFallFlying(),
				Component.literal("clearing the flag must stop the glide"));
		helper.succeed();
	}

	/** Item 3: the next hostile lands on the death tick; neutral mobs stay out. */
	@GameTest(maxTicks = 60)
	public void targetSwapIsInstantAndNeutralMobsStayOut(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		Zombie first = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(6, 1, 4));
		first.setNoAi(true);
		companion.setTarget(first);
		Zombie second = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(1, 1, 4));
		second.setNoAi(true);

		helper.runAfterDelay(6, () -> first.hurt(helper.getLevel().damageSources().generic(), 1000.0F));
		helper.runAfterDelay(13, () -> {
			String tail = companion.getDebugTracker().tailText(60);
			helper.assertTrue(companion.getTarget() == second,
					Component.literal("the next hostile must be acquired on the death tick, got "
							+ companion.getTarget() + ", tail:\n" + tail));
			helper.assertTrue(tail.contains("switched to"),
					Component.literal("the swap must be recorded, tail:\n" + tail));
		});
		// A zombie (injected target goal kept) picks the companion up; an
		// enderman (excluded from the injection) never does.
		Zombie[] late = new Zombie[1];
		Enderman[] enderman = new Enderman[1];
		helper.runAfterDelay(15, () -> {
			late[0] = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(4, 1, 7));
			enderman[0] = helper.spawn(EntityTypes.ENDERMAN, new BlockPos(7, 1, 6));
		});
		// The injected target goal ticks on its own interval, so give the
		// late zombie a full window before judging the acquisition.
		helper.runAfterDelay(34, () -> {
			helper.assertTrue(late[0] != null && late[0].getTarget() == companion,
					Component.literal("a zombie must acquire the companion, got "
							+ (late[0] == null ? "no zombie" : String.valueOf(late[0].getTarget()))));
			helper.assertTrue(enderman[0] != null && enderman[0].getTarget() != companion,
					Component.literal("an enderman must never be injected onto the companion, got "
							+ (enderman[0] == null ? "no enderman" : String.valueOf(enderman[0].getTarget()))));
			// Retire the AI entities and stand the companion down: nothing
			// from this structure may wander into a neighbouring test.
			if (late[0] != null) {
				late[0].discard();
			}
			if (enderman[0] != null) {
				enderman[0].discard();
			}
			companion.setTarget(null);
			companion.setCombatMode(CompanionEntity.COMBAT_MODE_PASSIVE);
			helper.succeed();
		});
	}

	/** Item 4: gap jumps launch only from the lip, at the exact spec speeds. */
	@GameTest(maxTicks = 30)
	public void gapJumpWaitsForTheLipAndUsesSpecSpeeds(GameTestHelper helper) {
		helper.assertTrue(Math.abs(CompanionLocomotion.TAKEOFF_LIP_DISTANCE - 0.45D) < 1.0E-9,
				Component.literal("the takeoff lip must be 0.45 blocks"));
		helper.assertTrue(CompanionLocomotion.jumpSpeedFor(1) == 0.24
						&& CompanionLocomotion.jumpSpeedFor(2) == 0.32
						&& CompanionLocomotion.jumpSpeedFor(3) == 0.40,
				Component.literal("gap speeds must be 0.24/0.32/0.40, got "
						+ CompanionLocomotion.jumpSpeedFor(1) + "/"
						+ CompanionLocomotion.jumpSpeedFor(2) + "/"
						+ CompanionLocomotion.jumpSpeedFor(3)));

		BlockPos takeoff = new BlockPos(3, 1, 3);
		Vec3 east = new Vec3(1, 0, 0);
		helper.assertFalse(CompanionLocomotion.atTakeoffLip(takeoff, 3.5, 3.5, east),
				Component.literal("the block centre (0.5 from the edge) is not the lip"));
		helper.assertTrue(CompanionLocomotion.atTakeoffLip(takeoff, 3.56, 3.5, east),
				Component.literal("0.44 from the outer edge must count as the lip"));
		helper.assertTrue(CompanionLocomotion.atTakeoffLip(takeoff, 3.6, 3.5, east),
				Component.literal("0.40 from the outer edge must count as the lip"));
		helper.assertFalse(CompanionLocomotion.atTakeoffLip(takeoff, 3.5, 3.5, new Vec3(-1, 0, 0)),
				Component.literal("heading west from the centre is also 0.5 away"));
		helper.succeed();
	}

	/** Item 5: the lead aim converges above a moving target; arrows get dodged. */
	@GameTest(maxTicks = 60)
	public void ballisticAimLeadsAndArrowDodgeProjectsTheRay(GameTestHelper helper) {
		Vec3 eye = new Vec3(0.0D, 64.0D, 0.0D);
		Vec3 targetPos = new Vec3(15.0D, 64.0D, 0.0D);
		Vec3 moving = CombatTactics.predictAimPoint(eye, targetPos, new Vec3(0.5D, 0.0D, 0.0D), 15.0D);
		helper.assertTrue(moving.y > targetPos.y,
				Component.literal("the ballistic arc must aim above the target, got " + moving));
		helper.assertTrue(moving.x > targetPos.x,
				Component.literal("the aim must lead the target's motion, got " + moving));
		Vec3 still = CombatTactics.predictAimPoint(eye, targetPos, Vec3.ZERO, 15.0D);
		helper.assertTrue(still.y > targetPos.y && Math.abs(still.x - targetPos.x) < 1.0E-6,
				Component.literal("a stationary target must get a pure gravity lift, got " + still));
		helper.assertTrue(CompanionCombatGoal.AIM_MAX_YAW_PER_TICK == 25.0F
						&& CompanionCombatGoal.SHIELD_IMPACT_LEAD_TICKS == 6
						&& CompanionCombatGoal.ARCHER_DRAW_RELEASE_TICKS == 10,
				Component.literal("aim cap / shield lead / release ticks must be 25 / 6 / 10"));

		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		Zombie target = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 4));
		target.setNoAi(true);
		companion.setTarget(target);
		AbstractArrow arrow = helper.spawn(EntityTypes.ARROW, new BlockPos(1, 1, 4));
		arrow.setPos(companion.getX() - 3.0D, companion.getY() + 0.4D, companion.getZ());
		arrow.shoot(1.0D, 0.02D, 0.0D, 0.5F, 0.0F);
		helper.runAfterDelay(20, () -> {
			String tail = companion.getDebugTracker().tailText(60);
			helper.assertTrue(tail.contains("matrix dodge"),
					Component.literal("an inbound arrow must be dodged, tail:\n" + tail));
			helper.succeed();
		});
	}

	/** Item 6: the mace smashes only on a real fall (never a super-jump). */
	@GameTest(maxTicks = 60)
	public void maceSmashesOnlyOnARealFall(GameTestHelper helper) {
		helper.assertTrue(Math.abs(CompanionCombatGoal.MACE_DROP_SMASH_RANGE - 3.8D) < 1.0E-9,
				Component.literal("the drop-smash range must be 3.8 blocks"));
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(4, 4, 4));
		Zombie below = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(4, 1, 4));
		below.setNoAi(true);
		companion.getInventory().setItem(CompanionEntity.SLOT_MAINHAND, new ItemStack(Items.MACE));
		companion.setTarget(below);
		helper.runAfterDelay(14, () -> {
			String tail = companion.getDebugTracker().tailText(60);
			helper.assertTrue(tail.contains("drop smash window"),
					Component.literal("a real fall must book the drop smash, tail:\n" + tail));
			helper.assertFalse(tail.contains("aerial slam launch"),
					Component.literal("flat ground must never super-jump, tail:\n" + tail));
			helper.succeed();
		});
	}

	/** Item 6: an unenchanted trident throw consumes the weapon. */
	@GameTest(maxTicks = 60)
	public void tridentThrowConsumesTheUnenchantedWeapon(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(1, 1, 1));
		Zombie target = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 7));
		target.setNoAi(true);
		companion.getInventory().setItem(CompanionEntity.SLOT_MAINHAND, new ItemStack(Items.TRIDENT));
		companion.setTarget(target);

		helper.runAfterDelay(50, () -> {
			String tail = companion.getDebugTracker().tailText(80);
			// The "consumed — retrievable" record only fires in the branch
			// that shrinks an unenchanted trident out of the main hand.
			helper.assertTrue(tail.contains("ranged finisher") && tail.contains("consumed"),
					Component.literal("the unenchanted trident must be thrown and consumed, tail:\n" + tail));
			helper.succeed();
		});
	}

	/** Item 7: the dynamic strike clock and the spacing constants. */
	@GameTest(maxTicks = 30)
	public void strikeClockMatchesTheWeaponAndTheTapsAreSpecExact(GameTestHelper helper) {
		helper.assertTrue(CompanionCombatGoal.strikeDelayFor(new ItemStack(Items.IRON_SWORD)) == 11,
				Component.literal("a sword must strike on tick 11, got "
						+ CompanionCombatGoal.strikeDelayFor(new ItemStack(Items.IRON_SWORD))));
		helper.assertTrue(CompanionCombatGoal.strikeDelayFor(new ItemStack(Items.TRIDENT)) == 16,
				Component.literal("a trident must strike on tick 16, got "
						+ CompanionCombatGoal.strikeDelayFor(new ItemStack(Items.TRIDENT))));
		helper.assertTrue(CompanionCombatGoal.strikeDelayFor(new ItemStack(Items.IRON_AXE)) == 18,
				Component.literal("an axe must strike on tick 18, got "
						+ CompanionCombatGoal.strikeDelayFor(new ItemStack(Items.IRON_AXE))));
		helper.assertTrue(CompanionCombatGoal.strikeDelayFor(new ItemStack(Items.MACE)) == 29,
				Component.literal("a mace must strike on tick 29, got "
						+ CompanionCombatGoal.strikeDelayFor(new ItemStack(Items.MACE))));
		helper.assertTrue(CompanionCombatGoal.strikeDelayFor(ItemStack.EMPTY) == 5,
				Component.literal("bare fists must strike on tick 5, got "
						+ CompanionCombatGoal.strikeDelayFor(ItemStack.EMPTY)));

		helper.assertTrue(CompanionCombatGoal.W_TAP_TICKS == 2
						&& CompanionCombatGoal.CREEPER_S_TAP_TICKS == 4,
				Component.literal("W-tap must be 2 ticks and creeper S-tap 4 ticks"));
		helper.assertTrue(Math.abs(CompanionCombatGoal.AXE_SHIELD_STUN_RANGE - 3.6D) < 1.0E-9
						&& Math.abs(CompanionCombatGoal.CREEPER_MELEE_SWELL - 0.45F) < 1.0E-6,
				Component.literal("axe shield-stun range 3.6 / creeper melee swell 0.45"));
		double fistReach = CombatTactics.attackRangeFor(ItemStack.EMPTY);
		helper.assertTrue(fistReach >= 2.75D && fistReach <= 2.96D,
				Component.literal("bare-fist reach must sit in the 2.75-2.96 band, got "
						+ fistReach));
		helper.succeed();
	}

	/** Item 7: the totem jumps to the off-hand the moment health hits 8. */
	@GameTest(maxTicks = 60)
	public void autoTotemRaisesToTheOffHandAtLowHealth(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		companion.setAutoEquipEnabled(true);
		// A live threat keeps combat engaged, which is exactly the state
		// the totem must still raise in (spec item 7).
		Zombie threat = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 4));
		threat.setNoAi(true);
		companion.getInventory().setItem(0, new ItemStack(Items.TOTEM_OF_UNDYING));
		helper.assertFalse(companion.getInventory().getItem(CompanionEntity.SLOT_OFFHAND).is(Items.TOTEM_OF_UNDYING),
				Component.literal("the totem must start in the backpack"));
		companion.hurt(helper.getLevel().damageSources().generic(),
				companion.getMaxHealth() - 7.0F);
		// The auto-equip pass runs on its 10-tick cadence; give it two
		// windows and report every gate if the totem still has not moved.
		helper.runAfterDelay(24, () -> {
			helper.assertTrue(companion.getInventory().getItem(CompanionEntity.SLOT_OFFHAND).is(Items.TOTEM_OF_UNDYING),
					Component.literal("the totem must be raised to the off-hand: hp="
							+ companion.getHealth() + "/" + companion.getMaxHealth()
							+ " autoEquip=" + companion.isAutoEquipEnabled()
							+ " engaged=" + companion.isCombatEngaged()
							+ " off-hand=" + companion.getInventory().getItem(CompanionEntity.SLOT_OFFHAND)
							+ " backpack0=" + companion.getInventory().getItem(0)
							+ ", tail:\n" + companion.getDebugTracker().tailText(40)));
			threat.discard();
			companion.setTarget(null);
			companion.setCombatMode(CompanionEntity.COMBAT_MODE_PASSIVE);
			helper.succeed();
		});
	}

	/** Item 8: the low-ground ban refuses the hop; the level control fires. */
	@GameTest(maxTicks = 60)
	public void bhopBansTheLowGroundAndKeepsTheControlHop(GameTestHelper helper) {
		helper.assertTrue(Math.abs(CompanionLocomotion.BHOP_FORWARD_SPEED - 0.375D) < 1.0E-9
						&& Math.abs(CompanionLocomotion.HEAD_HIT_MAX_SPEED - 0.462D) < 1.0E-9,
				Component.literal("bhop speed 0.375 / ceiling chain speed 0.462"));
		helper.assertTrue(Math.abs(CompanionLocomotion.BHOP_MIN_DESTINATION_DISTANCE - 5.5D) < 1.0E-9
						&& CompanionLocomotion.BHOP_MAX_YAW_DELTA == 20.0F,
				Component.literal("the runway gates must stay 5.5 blocks / 20 degrees"));

		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		// PASSIVE keeps the combat goal out of the probe: the gates under
		// test must be measured on a settled body, not mid chase-hop.
		companion.setCombatMode(CompanionEntity.COMBAT_MODE_PASSIVE);
		helper.setBlock(helper.absolutePos(new BlockPos(3, 2, 3)), Blocks.STONE);
		Zombie high = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(3, 3, 3));
		high.setNoAi(true);
		Zombie flat = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(6, 1, 4));
		flat.setNoAi(true);

		Runnable[] probe = new Runnable[1];
		final int[] attempt = {0};
		probe[0] = () -> {
			attempt[0]++;
			if (!companion.onGround() || companion.getDeltaMovement().y > 0.01D) {
				if (attempt[0] < 6) {
					helper.runAfterDelay(5, probe[0]);
					return;
				}
				helper.assertFalse(true, Component.literal(
						"the companion never settled enough to probe the bhop gate, delta="
								+ companion.getDeltaMovement()));
				return;
			}
			// Drive the heading from explicit motion so neither probe can
			// inherit a stale path or a stray acquired target.
			companion.getNavigation().stop();
			companion.setTarget(high);
			Vec3 up = yawVector(companion, high);
			companion.setYRot((float) Math.toDegrees(Math.atan2(-up.x, up.z)));
			companion.setDeltaMovement(up.x * 0.30D, 0.0D, up.z * 0.30D);
			helper.assertFalse(CompanionLocomotion.tryBhop(companion, 0.42),
					Component.literal("a target 0.40+ blocks higher must ban the bhop"));
			companion.getNavigation().stop();
			companion.setTarget(null);
			Vec3 level = yawVector(companion, flat);
			companion.setYRot((float) Math.toDegrees(Math.atan2(-level.x, level.z)));
			companion.setDeltaMovement(level.x * 0.30D, 0.0D, level.z * 0.30D);
			helper.assertTrue(CompanionLocomotion.tryBhop(companion, 0.42),
					Component.literal("the level control hop must still fire"));
			helper.succeed();
		};
		helper.runAfterDelay(6, probe[0]);
	}

	private static Vec3 yawVector(LivingEntity from, LivingEntity to) {
		double dx = to.getX() - from.getX();
		double dz = to.getZ() - from.getZ();
		double length = Math.hypot(dx, dz);
		return new Vec3(dx / length, 0.0D, dz / length);
	}

	/** Minimal ValueOutput that records the primitive save data for assertions. */
	private static final class RecordingValueOutput implements ValueOutput {
		final Map<String, Integer> ints = new HashMap<>();
		final Map<String, Boolean> booleans = new HashMap<>();

		@Override
		public <T> void store(String name, Codec<T> codec, T value) {
		}

		@Override
		public <T> void storeNullable(String name, Codec<T> codec, T value) {
		}

		@Override
		public <T> void store(MapCodec<T> codec, T value) {
		}

		@Override
		public void putBoolean(String name, boolean value) {
			this.booleans.put(name, value);
		}

		@Override
		public void putByte(String name, byte value) {
		}

		@Override
		public void putShort(String name, short value) {
		}

		@Override
		public void putInt(String name, int value) {
			this.ints.put(name, value);
		}

		@Override
		public void putLong(String name, long value) {
		}

		@Override
		public void putFloat(String name, float value) {
		}

		@Override
		public void putDouble(String name, double value) {
		}

		@Override
		public void putString(String name, String value) {
		}

		@Override
		public void putIntArray(String name, int[] value) {
		}

		@Override
		public ValueOutput child(String name) {
			return this;
		}

		@Override
		public ValueOutput.ValueOutputList childrenList(String name) {
			return new ValueOutput.ValueOutputList() {
				@Override
				public ValueOutput addChild() {
					return RecordingValueOutput.this;
				}

				@Override
				public void discardLast() {
				}

				@Override
				public boolean isEmpty() {
					return true;
				}
			};
		}

		@Override
		public <T> ValueOutput.TypedOutputList<T> list(String name, Codec<T> codec) {
			return new ValueOutput.TypedOutputList<T>() {
				@Override
				public void add(T value) {
				}

				@Override
				public boolean isEmpty() {
					return true;
				}
			};
		}

		@Override
		public void discard(String name) {
			this.ints.remove(name);
			this.booleans.remove(name);
		}

		@Override
		public boolean isEmpty() {
			return this.ints.isEmpty() && this.booleans.isEmpty();
		}
	}
}
