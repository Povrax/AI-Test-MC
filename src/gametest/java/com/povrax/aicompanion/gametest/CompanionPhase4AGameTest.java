package com.povrax.aicompanion.gametest;

import com.povrax.aicompanion.ai.combat.CompanionCombatGoal;
import com.povrax.aicompanion.ai.locomotion.HazardScanner;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.inventory.CompanionMenu;
import com.povrax.aicompanion.network.CompanionNetwork;
import com.povrax.aicompanion.registry.ModEntities;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * Phase 4A GameTests (spec items 1-5): strict armor slot filters, tamed
 * friendly-fire immunity, edge anti-push protection, lava-barrier target
 * disengage, the rhythmic shield counter window, and the Follow/Stay
 * payload.
 */
public class CompanionPhase4AGameTest {
	private static final BlockPos SPAWN_POS = new BlockPos(4, 1, 4);

	/** Strict armor filters + armor-aware shift-click routing (spec 4A item 2). */
	@GameTest
	public void strictArmorSlotFilters(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		CompanionMenu menu = new CompanionMenu(1, player.getInventory(), companion);

		Slot head = menu.slots.get(0);
		Slot chest = menu.slots.get(1);
		Slot legs = menu.slots.get(2);
		Slot feet = menu.slots.get(3);

		helper.assertTrue(head.mayPlace(new ItemStack(Items.IRON_HELMET)), "a helmet must fit the HEAD slot");
		helper.assertTrue(!head.mayPlace(new ItemStack(Items.IRON_CHESTPLATE)),
				"a chestplate must NOT fit the HEAD slot");
		helper.assertTrue(!head.mayPlace(new ItemStack(Items.ROTTEN_FLESH)),
				"rotten flesh must NOT fit an armor slot");
		helper.assertTrue(!head.mayPlace(new ItemStack(Items.STONE)), "blocks must NOT fit an armor slot");
		helper.assertTrue(chest.mayPlace(new ItemStack(Items.IRON_CHESTPLATE)),
				"a chestplate must fit the CHEST slot");
		helper.assertTrue(!chest.mayPlace(new ItemStack(Items.IRON_HELMET)),
				"a helmet must NOT fit the CHEST slot");
		helper.assertTrue(legs.mayPlace(new ItemStack(Items.IRON_LEGGINGS)),
				"leggings must fit the LEGS slot");
		helper.assertTrue(feet.mayPlace(new ItemStack(Items.IRON_BOOTS)), "boots must fit the FEET slot");
		helper.assertTrue(menu.slots.get(6).mayPlace(new ItemStack(Items.ROTTEN_FLESH)),
				"the backpack must accept anything");

		// Shift-click: junk goes to the backpack and never reaches armor;
		// a helmet routes straight to HEAD.
		player.getInventory().setItem(9, new ItemStack(Items.ROTTEN_FLESH));
		menu.quickMoveStack(player, 33);
		helper.assertTrue(companion.getInventory().getItem(0).is(Items.ROTTEN_FLESH),
				"junk must land in the backpack");
		helper.assertTrue(companion.getInventory().getItem(CompanionEntity.SLOT_HEAD).isEmpty(),
				"junk must NOT reach the HEAD slot");

		player.getInventory().setItem(10, new ItemStack(Items.IRON_HELMET));
		menu.quickMoveStack(player, 34);
		helper.assertTrue(companion.getInventory().getItem(CompanionEntity.SLOT_HEAD).is(Items.IRON_HELMET),
				"a helmet must route to the HEAD slot");
		helper.succeed();
	}

	/** Tamed companions never target the owner or same-owner pets (spec 4A item 3). */
	@GameTest
	public void tamedCompanionFriendlyFireImmunity(GameTestHelper helper) {
		Player owner = helper.makeMockPlayer(GameType.SURVIVAL);
		CompanionEntity first = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		first.tame(owner);
		CompanionEntity second = helper.spawnWithNoFreeWill(ModEntities.COMPANION, new BlockPos(6, 1, 6));
		second.tame(owner);
		Wolf wolf = helper.spawn(EntityTypes.WOLF, new BlockPos(2, 1, 6));
		wolf.tame(owner);
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(6, 1, 4));
		zombie.setNoAi(true);

		helper.assertFalse(first.canAttack(owner), "a tamed companion must never attack its owner");
		first.setTarget(owner);
		helper.assertTrue(first.getTarget() == null, "setTarget(owner) must be rejected");

		helper.assertFalse(first.canAttack(second), "same-owner companions must be protected");
		first.setTarget(second);
		helper.assertTrue(first.getTarget() == null, "setTarget(same-owner companion) must be rejected");

		helper.assertFalse(first.canAttack(wolf), "same-owner pets must be protected");

		helper.assertTrue(first.canAttack(zombie), "monsters must stay attackable");
		first.setTarget(zombie);
		helper.assertTrue(first.getTarget() == zombie, "setTarget(monster) must stick");
		helper.succeed();
	}

	/** Collision pushes are ignored next to lava or a cliff lip (spec 4A item 4). */
	@GameTest
	public void edgeAntiPushProtection(GameTestHelper helper) {
		// Flat stone floor with a lava pocket one block east of the guarded spot.
		for (int x = 0; x <= 8; x++) {
			for (int z = 0; z <= 8; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		helper.setBlock(new BlockPos(3, 1, 4), Blocks.LAVA);

		CompanionEntity guarded = helper.spawnWithNoFreeWill(ModEntities.COMPANION, new BlockPos(2, 1, 4));
		CompanionEntity open = helper.spawnWithNoFreeWill(ModEntities.COMPANION, new BlockPos(6, 1, 4));
		Zombie pusherA = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(2, 1, 4));
		pusherA.setNoAi(true);
		Zombie pusherB = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(6, 1, 4));
		pusherB.setNoAi(true);
		// Offset so Entity.push's dd >= 0.01 guard lets the push through.
		pusherA.setPos(pusherA.getX() + 0.6, pusherA.getY(), pusherA.getZ());
		pusherB.setPos(pusherB.getX() + 0.6, pusherB.getY(), pusherB.getZ());

		helper.runAfterDelay(3, () -> {
			guarded.push(pusherA);
			double guardedDelta = Math.abs(guarded.getDeltaMovement().x) + Math.abs(guarded.getDeltaMovement().z);
			helper.assertTrue(guardedDelta < 1.0E-9,
					Component.literal("no push may apply within 1.5 blocks of lava, got delta "
							+ guardedDelta));

			open.push(pusherB);
			double openDelta = Math.abs(open.getDeltaMovement().x) + Math.abs(open.getDeltaMovement().z);
			helper.assertTrue(openDelta > 1.0E-4,
					Component.literal("far from hazards the push must still apply, got delta " + openDelta));
			helper.succeed();
		});
	}

	/** A target across an uncrossable lava barrier is dropped (spec 4A item 4). */
	@GameTest(maxTicks = 80)
	public void lavaBarrierDropsTarget(GameTestHelper helper) {
		// Two stone islands separated by a 3-wide lava strip that cannot be
		// jumped (vanilla cannot clear a 3-block gap) and whose head-space is
		// lava at both walking levels, so no path can cross.
		for (int x = 0; x <= 2; x++) {
			for (int z = -1; z <= 9; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		for (int x = 6; x <= 8; x++) {
			for (int z = -1; z <= 9; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		for (int x = 3; x <= 5; x++) {
			for (int z = -30; z <= 36; z++) {
				helper.setBlock(new BlockPos(x, 1, z), Blocks.LAVA);
			}
		}

		// Full AI (combat goal required to evaluate the disengage).
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);

		BlockPos from = helper.absolutePos(new BlockPos(1, 1, 4));
		BlockPos to = helper.absolutePos(new BlockPos(7, 1, 4));
		helper.assertTrue(HazardScanner.isLavaBarrierBetween(helper.getLevel(),
				new Vec3(from.getX() + 0.5, from.getY() + 0.5, from.getZ() + 0.5),
				new Vec3(to.getX() + 0.5, to.getY() + 0.5, to.getZ() + 0.5)),
				"lava must sit between the two islands");

		helper.runAfterDelay(40, () -> {
			helper.assertTrue(companion.getTarget() == null,
					Component.literal("the target across the lava barrier must be dropped, got "
							+ companion.getTarget()));
			helper.assertTrue(companion.getDebugTracker().tailText(60).contains("lava barrier"),
					Component.literal("the disengage must be recorded, got:\n"
							+ companion.getDebugTracker().tailText(60)));
			helper.succeed();
		});
	}

	/** Rhythmic cooldown-synchronized shield: 14-16 tick counter window (spec 4A item 5). */
	@GameTest(maxTicks = 80)
	public void rhythmicShieldCounterWindow(GameTestHelper helper) {
		helper.assertTrue(CompanionCombatGoal.SHIELD_COUNTER_WINDOW_TICKS >= 14
				&& CompanionCombatGoal.SHIELD_COUNTER_WINDOW_TICKS <= 16,
				Component.literal("counter window must be 14-16 ticks, got "
						+ CompanionCombatGoal.SHIELD_COUNTER_WINDOW_TICKS));
		helper.assertTrue(CompanionCombatGoal.ENEMY_STRIKE_LEAD_TICKS == 4,
				Component.literal("the shield must rise 4 ticks before the strike"));
		helper.assertTrue(CompanionCombatGoal.shieldRaiseReady(4, 0), "ready at lead 4 outside the window");
		helper.assertFalse(CompanionCombatGoal.shieldRaiseReady(5, 0), "not ready at lead 5");
		helper.assertFalse(CompanionCombatGoal.shieldRaiseReady(0, 15), "the window must block raising");

		// Live shield: a wall right behind the companion blocks the
		// post-strike pullback (the ring destination lies beyond it and the
		// detour exceeds ground navigation's 32-block path length), so the
		// pair stays inside melee range: the shield raises, a blocked blow
		// opens the counter window, and the shield rises again after it.
		for (int x = -1; x <= 8; x++) {
			for (int z = -2; z <= 6; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		for (int z = -30; z <= 34; z++) {
			for (int y = 1; y <= 3; y++) {
				helper.setBlock(new BlockPos(0, y, z), Blocks.STONE);
			}
		}

		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(1, 1, 4));
		companion.getInventory().setItem(CompanionEntity.SLOT_OFFHAND, new ItemStack(Items.SHIELD));
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(3, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);

		// Window opens on the injected hurt edge (t5 or t6 depending on the
		// callback phase); it runs 15 ticks from there.
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(companion.isUsingItem(),
					Component.literal("the shield must be up inside melee range before the block"));
			companion.hurtTime = 10; // a blocked blow lands
		});
		helper.runAfterDelay(13, () ->
				helper.assertFalse(companion.isUsingItem(),
						Component.literal("the shield must stay down inside the counter window")));
		helper.runAfterDelay(19, () ->
				helper.assertFalse(companion.isUsingItem(),
						Component.literal("the shield must still be down at the end of the window")));
		helper.runAfterDelay(28, () -> {
			helper.assertTrue(companion.isUsingItem(),
					Component.literal("the shield must rise again after the window, got tail:\n"
							+ companion.getDebugTracker().tailText(60)));
			helper.assertTrue(companion.getDebugTracker().tailText(60).contains("counter window"),
					Component.literal("the blocked blow must be recorded, got:\n"
							+ companion.getDebugTracker().tailText(60)));
			helper.succeed();
		});
	}

	/**
	 * The Follow/Stay payload toggles the MOVEMENT STANCE for the owner
	 * only (spec 4A item 2 + Phase 6 spec 6 item 1). Sitting is a
	 * separate right-click order that forces STAY, and switching back to
	 * FOLLOW from a seated hold stands the companion up.
	 */
	@GameTest
	public void followTogglePayloadSwitchesOrder(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		Player owner = helper.makeMockPlayer(GameType.SURVIVAL);
		companion.tame(owner);

		helper.assertFalse(companion.isStanceStay(), "the companion starts following");
		helper.assertFalse(companion.isMovementLocked(), "nothing holds the companion yet");
		CompanionNetwork.handleToggleFollow(owner, companion.getId());
		helper.assertTrue(companion.isStanceStay(), "the owner's toggle must switch to stay");
		helper.assertTrue(companion.isMovementLocked(), "STAY must lock movement");
		CompanionNetwork.handleToggleFollow(owner, companion.getId());
		helper.assertFalse(companion.isStanceStay(), "the owner's toggle must switch back to follow");
		helper.assertFalse(companion.isMovementLocked(), "FOLLOW must release the hold");

		// Seated: the hold order reads STAY and walking is impossible.
		companion.setOrderedToSit(true);
		helper.assertTrue(companion.isStanceStay(), "sitting must force the STAY stance");
		helper.assertTrue(companion.isMovementLocked(), "a seated companion can never walk");
		// Toggling back to FOLLOW from a seated hold stands it up (spec 6 item 1).
		CompanionNetwork.handleToggleFollow(owner, companion.getId());
		helper.assertFalse(companion.isOrderedToSit(), "switching to FOLLOW must stand the companion up");
		helper.assertFalse(companion.isStanceStay(), "the stance must read FOLLOW after standing");

		companion.setOrderedToSit(true);
		Player stranger = helper.makeMockPlayer(GameType.SURVIVAL);
		CompanionNetwork.handleToggleFollow(stranger, companion.getId());
		helper.assertTrue(companion.isOrderedToSit(), "a non-owner must not toggle the order");
		helper.assertTrue(companion.isStanceStay(), "a non-owner must not touch the stance");
		helper.succeed();
	}
}
