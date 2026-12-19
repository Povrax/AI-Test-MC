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
 * Round-3 spec GameTests (spec items 1-8): stance cycle, seated elytra,
 * instant target swap, spec-speed gap jump, ballistic aim and arrow dodge,
 * mace smash fall rule, trident throw, the weapon strike clock, the auto-totem
 * off-hand raise and the low-ground bhop ban. These tests moved out of
 * {@link CompanionPolishGameTest} during the zero-behaviour refactor; they are
 * byte-for-byte the same test bodies.
 */
public class CompanionRound3GameTest {
	private static final BlockPos SPAWN_POS = new BlockPos(4, 1, 4);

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
