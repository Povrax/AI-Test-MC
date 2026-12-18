package com.povrax.aicompanion.gametest;

import com.povrax.aicompanion.ai.combat.CompanionCombatGoal;
import com.povrax.aicompanion.ai.combat.CombatTactics;
import com.povrax.aicompanion.ai.equipment.GearScoring;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.registry.ModEntities;
import com.povrax.aicompanion.registry.ModItems;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MaceItem;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Phase 6 GameTests (spec items 1-7): the elevation-correct hitbox aim, the
 * Sword &gt; Axe &gt; Mace &gt; Trident weapon tier, the mace smash fall
 * threshold, the g=0.05 potion mortar arc, the 3-block creeper blast radius,
 * the PICKUP and AUTO-EQUIP toggles, the 20-tick bow draw, Creeper threat
 * priority, strict kiting with an empty hand, and the Elytra air-follow.
 */
public class CompanionPhase6GameTest {
	private static final BlockPos SPAWN_POS = new BlockPos(4, 1, 4);

	/**
	 * Flips {@code Entity.FLAG_FALL_FLYING} on an arbitrary entity. The flag
	 * setter is {@code protected} in vanilla, so the test drives it through
	 * reflection — the same bit {@code isFallFlying()} reads back.
	 */
	private static void setGlideFlag(net.minecraft.world.entity.Entity entity, boolean value) {
		try {
			java.lang.reflect.Method method = net.minecraft.world.entity.Entity.class
					.getDeclaredMethod("setSharedFlag", int.class, boolean.class);
			method.setAccessible(true);
			method.invoke(entity, 7, value);
		} catch (ReflectiveOperationException error) {
			throw new IllegalStateException("cannot flip the fall-flying flag", error);
		}
	}

	// ------------------------------------------------------------------
	// Spec 6 item 5: elevation-correct aim + threat/movement constants
	// ------------------------------------------------------------------

	/** Spec 6 item 5: aim at the closest reachable point of the AABB. */
	@GameTest
	public void closestPointOnBoxClampsToHitbox(GameTestHelper helper) {
		AABB box = new AABB(0.0, 64.0, 0.0, 1.0, 66.0, 1.0);

		// Eye level inside the box: the crosshair line passes straight
		// through the mob instead of snapping to head or feet.
		Vec3 level = CombatTactics.closestPointOnBox(box, new Vec3(-5.0, 65.5, 0.5));
		helper.assertTrue(level.distanceTo(new Vec3(0.0, 65.5, 0.5)) < 1.0E-9,
				Component.literal("a level shot must land on the near face, got " + level));

		// Shooting down: clamp to the top face, never through the box.
		Vec3 above = CombatTactics.closestPointOnBox(box, new Vec3(0.5, 80.0, 0.5));
		helper.assertTrue(above.distanceTo(new Vec3(0.5, 66.0, 0.5)) < 1.0E-9,
				Component.literal("a shot from above must clamp to the top face, got " + above));

		// Shooting up: clamp to the bottom face, never short of the box.
		Vec3 below = CombatTactics.closestPointOnBox(box, new Vec3(0.5, 10.0, 0.5));
		helper.assertTrue(below.distanceTo(new Vec3(0.5, 64.0, 0.5)) < 1.0E-9,
				Component.literal("a shot from below must clamp to the bottom face, got " + below));

		helper.assertTrue(box.contains(level) && box.contains(above) && box.contains(below),
				Component.literal("every aim point must sit inside the hitbox"));
		helper.succeed();
	}

	/** Spec 6 items 5+6: Sword &gt; Axe &gt; Mace &gt; Trident &gt; Pickaxe. */
	@GameTest
	public void weaponTierRanksMaceAndTrident(GameTestHelper helper) {
		helper.assertTrue(GearScoring.weaponTier(new ItemStack(Items.IRON_SWORD))
						== GearScoring.TIER_SWORD,
				Component.literal("a sword must keep the top tier"));
		helper.assertTrue(GearScoring.weaponTier(new ItemStack(Items.MACE))
						== GearScoring.TIER_MACE,
				Component.literal("a mace must count as a real melee weapon"));
		helper.assertTrue(GearScoring.weaponTier(new ItemStack(Items.TRIDENT))
						== GearScoring.TIER_TRIDENT,
				Component.literal("a trident must count as a real melee weapon"));
		helper.assertTrue(GearScoring.weaponTier(new ItemStack(Items.IRON_PICKAXE))
						== GearScoring.TIER_PICKAXE,
				Component.literal("a pickaxe must rank below the trident"));
		helper.assertTrue(GearScoring.weaponTier(new ItemStack(Items.BOW)) == 0,
				Component.literal("a bow is not a melee weapon"));
		helper.assertTrue(GearScoring.weaponTier(ItemStack.EMPTY) == 0,
				Component.literal("an empty hand is not a melee weapon"));
		helper.assertTrue(GearScoring.TIER_SWORD > GearScoring.TIER_AXE
						&& GearScoring.TIER_AXE > GearScoring.TIER_MACE
						&& GearScoring.TIER_MACE > GearScoring.TIER_TRIDENT
						&& GearScoring.TIER_TRIDENT > GearScoring.TIER_PICKAXE,
				Component.literal("the melee order must stay Sword > Axe > Mace > Trident > Pickaxe"));
		helper.succeed();
	}

	/** Spec 6 item 6: the mace smash only arms past the 1.5-block fall. */
	@GameTest
	public void maceSmashNeedsFallDistance(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		helper.assertFalse(companion.isFallFlying(),
				Component.literal("a grounded companion is never fall-flying"));

		companion.fallDistance = 0.0F;
		helper.assertFalse(MaceItem.canSmashAttack(companion),
				Component.literal("no fall distance means no smash"));
		companion.fallDistance = 1.5F;
		helper.assertFalse(MaceItem.canSmashAttack(companion),
				Component.literal("1.5 blocks exactly is still under the threshold"));
		companion.fallDistance = 1.6F;
		helper.assertTrue(MaceItem.canSmashAttack(companion),
				Component.literal("past 1.5 blocks the vanilla smash must arm"));
		companion.fallDistance = 0.0F;
		helper.succeed();
	}

	/** Spec 6 item 5: the creeper's real blast radius is 3 blocks. */
	@GameTest
	public void creeperBlastRadiusIsThreeBlocks(GameTestHelper helper) {
		helper.assertTrue(CombatTactics.CREEPER_BLAST_RADIUS == 3.0,
				Component.literal("the vanilla creeper radius must be 3 blocks, got "
						+ CombatTactics.CREEPER_BLAST_RADIUS));
		helper.assertFalse(CombatTactics.blastEscapeClears(2.0, 0.9F),
				Component.literal("inside the radius with a burning fuse there is no escape"));
		helper.succeed();
	}

	// ------------------------------------------------------------------
	// Spec 6 item 4: the offensive potion mortar
	// ------------------------------------------------------------------

	/** Spec 6 item 4: an exact g=0.05 ballistic arc, accurate and precise. */
	@GameTest
	public void offensivePotionArcIsBalistic(GameTestHelper helper) {
		Vec3 from = new Vec3(0.0, 64.0, 0.0);
		Vec3 to = new Vec3(9.0, 67.0, 0.0);

		Vec3 velocity = CompanionCombatGoal.ballisticVelocity(from, to, 0.9);
		helper.assertTrue(velocity != null,
				Component.literal("a distant target must yield a launch vector"));

		double flightTicks = 9.0 / 0.9; // horizontal distance / launch speed
		helper.assertTrue(Math.abs(Math.hypot(velocity.x, velocity.z) - 0.9) < 1.0E-9,
				Component.literal("the horizontal launch speed must be exact, got "
						+ Math.hypot(velocity.x, velocity.z)));
		double expectedVy = (3.0 + 0.5D * 0.05D * flightTicks * flightTicks) / flightTicks;
		helper.assertTrue(Math.abs(velocity.y - expectedVy) < 1.0E-9,
				Component.literal("vy must solve dy + 0.5*g*t^2 over t with g=0.05, got "
						+ velocity.y + " expected " + expectedVy));

		// A target directly overhead has no horizontal direction to build on.
		helper.assertTrue(CompanionCombatGoal.ballisticVelocity(from, new Vec3(0.0, 70.0, 0.0),
						0.9) == null,
				Component.literal("a target straight up must yield no vector"));

		// The throw is classified by id path, so long/strong variants match too.
		helper.assertFalse(CompanionCombatGoal.isOffensivePotion(new ItemStack(Items.POTION)),
				Component.literal("a plain water bottle is not an offensive potion"));
		helper.succeed();
	}

	// ------------------------------------------------------------------
	// Spec 6 item 2: pickup + auto-equip toggles
	// ------------------------------------------------------------------

	/** Spec 6 item 2: PICKUP OFF ignores drops, ON collects them. */
	@GameTest(maxTicks = 70)
	public void pickupToggleGatesGroundItems(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		helper.assertTrue(companion.isPickupEnabled(),
				Component.literal("pickup must default to ON"));
		companion.toggleSetting(CompanionEntity.SETTING_PICKUP);
		helper.assertFalse(companion.isPickupEnabled(),
				Component.literal("the toggle must switch pickup OFF"));

		ItemEntity drop = new ItemEntity(helper.getLevel(),
				SPAWN_POS.getX() + 0.5, SPAWN_POS.getY() + 0.5, SPAWN_POS.getZ() + 0.5,
				new ItemStack(Items.IRON_INGOT, 3));
		drop.setPickUpDelay(0);
		helper.getLevel().addFreshEntity(drop);

		helper.runAfterDelay(20, () -> {
			helper.assertFalse(companion.getInventory().getItem(0).is(Items.IRON_INGOT),
					Component.literal("PICKUP OFF must ignore the drop, inventory holds "
							+ companion.getInventory().getItem(0)));
			helper.assertTrue(drop.isAlive(),
					Component.literal("PICKUP OFF must leave the item entity on the ground"));
			companion.toggleSetting(CompanionEntity.SETTING_PICKUP);
			helper.assertTrue(companion.isPickupEnabled(),
					Component.literal("the toggle must switch pickup back ON"));
		});
		helper.runAfterDelay(50, () -> {
			helper.assertTrue(companion.getInventory().getItem(0).is(Items.IRON_INGOT),
					Component.literal("PICKUP ON must collect the drop, inventory holds "
							+ companion.getInventory().getItem(0)));
			helper.assertFalse(drop.isAlive(),
					Component.literal("the collected item entity must be gone"));
			helper.assertTrue(companion.getDebugTracker().tailText(300).contains("picked up"),
					Component.literal("the pickup must be recorded, got:\n"
							+ companion.getDebugTracker().tailText(300)));
			helper.succeed();
		});
	}

	/** Spec 6 item 2: AUTO-EQUIP takes the objectively best piece. */
	@GameTest(maxTicks = 60)
	public void autoEquipSelectsBestHelmet(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		helper.assertTrue(companion.isAutoEquipEnabled(),
				Component.literal("auto-equip must default to ON"));
		companion.getInventory().setItem(0, new ItemStack(Items.LEATHER_HELMET));
		companion.getInventory().setItem(1, new ItemStack(Items.IRON_HELMET));

		helper.runAfterDelay(40, () -> {
			helper.assertTrue(companion.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET),
					Component.literal("the objectively best helmet must be equipped, got "
							+ companion.getItemBySlot(EquipmentSlot.HEAD)));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// Spec 6 item 3: the 20-tick bow draw
	// ------------------------------------------------------------------

	/** Spec 6 item 3: the bow draws for 20 ticks before it looses. */
	@GameTest(maxTicks = 70)
	public void bowDrawHoldsForTwentyTicks(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(2, 1, 4));
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(12, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);
		companion.getInventory().setItem(CompanionEntity.SLOT_MAINHAND, new ItemStack(Items.BOW));
		companion.getInventory().setItem(0, new ItemStack(Items.ARROW, 16));

		helper.runAfterDelay(12, () -> {
			helper.assertTrue(companion.isUsingItem(),
					Component.literal("the bow must still be drawing at tick 12 — a 20-tick "
							+ "draw is never instant, tail:\n"
							+ companion.getDebugTracker().tailText(200)));
			helper.assertFalse(companion.getDebugTracker().tailText(200).contains("fired at"),
					Component.literal("no arrow may leave before the draw completes, got:\n"
							+ companion.getDebugTracker().tailText(200)));
		});
		helper.runAfterDelay(40, () -> {
			helper.assertTrue(companion.getDebugTracker().tailText(300).contains("fired at"),
					Component.literal("the bow must loose a real arrow once the draw ends, got:\n"
							+ companion.getDebugTracker().tailText(300)));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// Spec 6 item 5: threat priority + strict kiting
	// ------------------------------------------------------------------

	/** Spec 6 item 5: a closing Creeper outranks the mob already targeted. */
	@GameTest(maxTicks = 40)
	public void creeperPriorityOverridesCurrentTarget(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(8, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);
		helper.assertTrue(companion.getTarget() == zombie,
				Component.literal("the zombie must start as the current target"));

		Creeper creeper = helper.spawn(EntityTypes.CREEPER, new BlockPos(11, 1, 4));
		creeper.setNoAi(true);

		helper.runAfterDelay(8, () -> {
			helper.assertTrue(companion.getTarget() == creeper,
					Component.literal("a creeper inside the priority range must outrank the "
							+ "zombie, got "
							+ (companion.getTarget() == null ? "null"
									: companion.getTarget().getType().toShortString())));
			helper.assertTrue(companion.getDebugTracker().tailText(200).contains("creeper priority"),
					Component.literal("the threat switch must be recorded, got:\n"
							+ companion.getDebugTracker().tailText(200)));
			helper.succeed();
		});
	}

	/** Spec 6 item 5: no melee weapon means kiting, never trading blows. */
	@GameTest(maxTicks = 70)
	public void unarmedCompanionHoldsTheKiteRing(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(9, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);

		helper.runAfterDelay(45, () -> {
			double distance = companion.distanceTo(zombie);
			helper.assertTrue(distance >= 3.0,
					Component.literal("an unarmed companion must kite, never charge inside the "
							+ "ring — distance " + distance + ", tail:\n"
							+ companion.getDebugTracker().tailText(300)));
			helper.assertTrue(companion.getDebugTracker().tailText(300).contains("unarmed"),
					Component.literal("the strict-kite rule must be recorded, got:\n"
							+ companion.getDebugTracker().tailText(300)));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// Spec 6 item 7c: Elytra air-follow
	// ------------------------------------------------------------------

	/** Spec 6 item 7c: deploy, boost and stow the glider with the owner. */
	@GameTest(maxTicks = 50)
	public void elytraFollowDeploysWhenOwnerGlides(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(4, 7, 4));
		Player owner = helper.makeMockPlayer(GameType.SURVIVAL);
		companion.tame(owner);
		companion.getInventory().setItem(CompanionEntity.SLOT_CHEST, new ItemStack(Items.ELYTRA));
		companion.getInventory().setItem(0, new ItemStack(Items.FIREWORK_ROCKET, 8));
		// The mock owner is gliding. Entity.setSharedFlag is protected, so
		// the test reaches it reflectively instead of through a public API.
		setGlideFlag(owner, true);

		helper.runAfterDelay(4, () -> {
			helper.assertFalse(companion.onGround(),
					Component.literal("the companion must still be airborne at tick 4"));
			helper.assertTrue(companion.isFallFlying(),
					Component.literal("the elytra must deploy while the owner is gliding, tail:\n"
							+ companion.getDebugTracker().tailText(200)));
		});
		helper.runAfterDelay(30, () -> {
			helper.assertTrue(companion.getDebugTracker().tailText(300).contains("firework"),
					Component.literal("the companion must burn a rocket to keep up, got:\n"
							+ companion.getDebugTracker().tailText(300)));
			// The owner touches down.
			setGlideFlag(owner, false);
		});
		helper.runAfterDelay(38, () -> {
			helper.assertFalse(companion.isFallFlying(),
					Component.literal("the glider must stow once the owner lands, tail:\n"
							+ companion.getDebugTracker().tailText(300)));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// Spec 6 item 3: the crossbow charge
	// ------------------------------------------------------------------

	/** Spec 6 item 3: a crossbow must charge fully before it looses. */
	@GameTest(maxTicks = 90)
	public void crossbowChargesBeforeRelease(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(2, 1, 4));
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(12, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);
		companion.getInventory().setItem(CompanionEntity.SLOT_MAINHAND,
				new ItemStack(Items.CROSSBOW));
		companion.getInventory().setItem(0, new ItemStack(Items.ARROW, 16));

		helper.runAfterDelay(15, () -> {
			helper.assertTrue(companion.isUsingItem(),
					Component.literal("the crossbow must still be charging at tick 15, tail:\n"
							+ companion.getDebugTracker().tailText(200)));
			helper.assertFalse(companion.getDebugTracker().tailText(200)
							.contains("charged shot released"),
					Component.literal("the crossbow must not loose before it is charged, got:\n"
							+ companion.getDebugTracker().tailText(200)));
		});
		helper.runAfterDelay(50, () -> {
			helper.assertTrue(companion.getDebugTracker().tailText(300)
							.contains("charged shot released"),
					Component.literal("the crossbow must release once charged, got:\n"
							+ companion.getDebugTracker().tailText(300)));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// Spec 6 item 4: the offensive potion mortar (live)
	// ------------------------------------------------------------------

	/** Spec 6 item 4: a distant Harming splash is consumed and thrown. */
	@GameTest(maxTicks = 60)
	public void offensivePotionMortarConsumesTheStack(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(12, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);

		ItemStack potion = new ItemStack(Items.SPLASH_POTION);
		potion.set(DataComponents.POTION_CONTENTS, new PotionContents(Potions.HARMING));
		companion.getInventory().setItem(0, potion);
		helper.assertTrue(CompanionCombatGoal.isOffensivePotion(potion),
				Component.literal("a splash of harming must classify as offensive"));

		helper.runAfterDelay(30, () -> {
			helper.assertTrue(companion.getInventory().getItem(0).isEmpty(),
					Component.literal("the mortar must consume the potion, still holds "
							+ companion.getInventory().getItem(0)));
			helper.assertTrue(companion.getDebugTracker().tailText(300).contains("mortar"),
					Component.literal("the mortar throw must be recorded, got:\n"
							+ companion.getDebugTracker().tailText(300)));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// Spec 6 item 7a: spawn eggs never clone a companion
	// ------------------------------------------------------------------

	/** Spec 6 item 7a: a spawn egg on an existing companion spawns nothing. */
	@GameTest(maxTicks = 30)
	public void spawnEggOnCompanionNeverClones(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.COMPANION_SPAWN_EGG));

		AABB box = companion.getBoundingBox().inflate(6.0);
		int before = helper.getLevel().getEntitiesOfClass(CompanionEntity.class, box).size();
		helper.assertTrue(before == 1,
				Component.literal("exactly one companion must start in the box, got " + before));

		InteractionResult result = companion.interact(player, InteractionHand.MAIN_HAND,
				new Vec3(companion.getX(), companion.getY() + companion.getBbHeight() * 0.5,
						companion.getZ()));
		helper.assertTrue(result.consumesAction(),
				Component.literal("the spawn egg interaction must be consumed, got " + result));

		helper.runAfterDelay(10, () -> {
			int after = helper.getLevel().getEntitiesOfClass(CompanionEntity.class,
					companion.getBoundingBox().inflate(6.0)).size();
			helper.assertTrue(after == 1,
					Component.literal("a spawn egg must never clone a companion — before "
							+ before + ", after " + after));
			helper.succeed();
		});
	}
}
