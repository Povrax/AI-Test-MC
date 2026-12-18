package com.povrax.aicompanion.gametest;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.item.component.ChargedProjectiles;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import com.povrax.aicompanion.ai.combat.CompanionCombatGoal;
import com.povrax.aicompanion.ai.combat.CombatTactics;
import com.povrax.aicompanion.ai.locomotion.CompanionLocomotion;
import com.povrax.aicompanion.ai.follow.CompanionFollowGoal;
import com.povrax.aicompanion.ai.locomotion.ParkourPlanner;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.entity.CompanionPullPose;
import com.povrax.aicompanion.registry.ModEntities;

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

	/** 0.42 Y + 0.36 forward, plus the no-ceiling launch constants. */
	@GameTest(maxTicks = 60)
	public void sprintJumpUsesVanillaShapeAndSkipsTheCeiling(GameTestHelper helper) {
		helper.assertTrue(CombatTactics.BHOP_DISTANCE == 4.5,
				Component.literal("the follow bhop threshold must be 4.5 blocks, got "
						+ CombatTactics.BHOP_DISTANCE));
		helper.assertTrue(Math.abs(CompanionLocomotion.BHOP_FORWARD_SPEED - 0.36D) < 1.0E-9,
				Component.literal("the sprint-jump forward speed must be the vanilla 0.36, got "
						+ CompanionLocomotion.BHOP_FORWARD_SPEED));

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

		// A deliberately slow inbound volley: a full-power arrow crosses
		// the whole structure inside two ticks, so it is already gone by
		// the time canUse() (throttled to one check per 20 game ticks)
		// has even let the combat goal start. Crawling in from x=6 it is
		// still in the air — and inside the 10-tick urgent window — for
		// the whole assertion period.
		// Launch the volley AFTER the fight is live (canUse() only gets
		// one check per 20 game ticks) and high enough that the parabolic
		// arc has not yet dropped it onto the floor when we look — a shot
		// from y=2 lands inside six ticks, long before the shield pass
		// ever runs. From y=4 it is still inbound at t25.
		AbstractArrow[] volley = new AbstractArrow[1];
		helper.runAfterDelay(15, () -> {
			// Spawn AND launch together at chest height, on a shallow arc
			// aimed straight into the companion's torso. A volley loosed
			// from y=2 (or from above the structure) flies over the top
			// of dangerZone — getBoundingBox().inflate(0.6) — so
			// nearestIncomingArrowWithin() never sees it, and one parked
			// at tick 0 has already stuck into the floor by the time the
			// shot is taken.
			volley[0] = helper.spawn(EntityTypes.ARROW, new BlockPos(4, 1, 4));
			volley[0].shoot(-1.0D, 0.04D, 0.0D, 0.35F, 0.0F);
		});

		helper.runAfterDelay(20, () -> {
			String tail = companion.getDebugTracker().tailText(400);
			AbstractArrow shot = volley[0];
			int arrowsNearby = helper.getLevel().getEntitiesOfClass(AbstractArrow.class,
					companion.getBoundingBox().inflate(16.0)).size();
			helper.assertTrue(companion.isUsingItem(),
					Component.literal("an arrow about to land must raise the shield (arrows in "
							+ "range=" + arrowsNearby + ", shot=" + (shot != null)
							+ (shot != null ? ", alive=" + shot.isAlive()
									+ ", at=" + shot.blockPosition().toShortString()
									+ ", vel=" + shot.getDeltaMovement() : "")
							+ "), tail:\n" + tail));
			helper.assertTrue(tail.contains("arrow") || tail.contains("shield"),
					Component.literal("the arrow read must be recorded, tail:\n" + tail));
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
}
