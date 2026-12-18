package com.povrax.aicompanion.gametest;

import java.util.List;

import com.povrax.aicompanion.ai.combat.CombatTactics;
import com.povrax.aicompanion.ai.cookie.TestCookie;
import com.povrax.aicompanion.ai.locomotion.HazardScanner;
import com.povrax.aicompanion.ai.locomotion.ParkourDriver;
import com.povrax.aicompanion.ai.locomotion.ParkourPlanner;
import com.povrax.aicompanion.ai.locomotion.WaterAssist;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.inventory.CompanionMenu;
import com.povrax.aicompanion.registry.ModEntities;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import net.fabricmc.fabric.api.gametest.v1.GameTest;

/**
 * Phase 3B game tests (spec 3B items 1-6): fast-mob expanded kite rings,
 * vanilla swim-speed caps, hazard-safe 360° breakout rays, the 33 + 36 slot
 * menu with shift-click transfer, ground pickup pickup-delay gating, shield
 * blocking, the PvP healing retreat and the controlled diagonal corner hop.
 */
public final class CompanionPhase3BGameTest {
	private static final BlockPos SPAWN_POS = new BlockPos(4, 1, 4);

	// ------------------------------------------------------------------
	// Spec 3B item 4: mob-speed-adaptive kiting
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 120)
	public void fastMobExpandsKiteRing(GameTestHelper helper) {
		// Standard vanilla-pace mobs hold the 3.8 ring; fast / baby / leap
		// mobs (speed >= 0.28 or isBaby) force the expanded 5.0 ring.
		helper.assertTrue(CombatTactics.kiteRingDistance(0.23, false) == 3.8,
				Component.literal("a zombie (0.23) must hold the standard 3.8 ring"));
		helper.assertTrue(CombatTactics.kiteRingDistance(0.25, false) == 3.8,
				Component.literal("skeleton/creepers (0.25) must hold the standard 3.8 ring"));
		helper.assertTrue(CombatTactics.kiteRingDistance(0.345, true) == 5.0,
				Component.literal("a baby zombie (0.345) must expand the ring to 5.0"));
		helper.assertTrue(CombatTactics.kiteRingDistance(0.28, false) == 5.0,
				Component.literal("an angry zombified piglin (0.28) must expand the ring to 5.0"));
		helper.assertTrue(CombatTactics.kiteRingDistance(0.30, false) == 5.0,
				Component.literal("a spider (0.30) must expand the ring to 5.0"));
		helper.assertTrue(CombatTactics.kiteRingDistance(0.35, false) == 5.0,
				Component.literal("a vindicator (0.35) must expand the ring to 5.0"));

		// Live: a baby-zombie target must drive the expanded 5.0 ring.
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		Zombie baby = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(6, 1, 4));
		baby.setBaby(true);
		baby.setNoAi(true);
		companion.setTarget(baby);
		helper.runAfterDelay(70, () -> {
			String tail = companion.getDebugTracker().tailText(70);
			helper.assertTrue(tail.contains("r=5.0"),
					Component.literal("a baby-zombie target must kite on the expanded 5.0 ring, got:\n"
							+ tail));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// Spec 3B item 5: vanilla swim-speed caps
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 20)
	public void vanillaSwimSpeedCaps(GameTestHelper helper) {
		helper.assertTrue(WaterAssist.DIVE_HORIZONTAL_SPEED == 0.12,
				Component.literal("underwater swim must cap at the vanilla 0.12 horizontal, got "
						+ WaterAssist.DIVE_HORIZONTAL_SPEED));
		helper.assertTrue(WaterAssist.SURFACE_ASCENT_SPEED == 0.14,
				Component.literal("surface ascent must cap at the vanilla 0.14 vertical, got "
						+ WaterAssist.SURFACE_ASCENT_SPEED));

		Vec3 dive = WaterAssist.diveVelocity(new Vec3(0.0, 10.0, 0.0), new Vec3(5.0, 5.0, 0.0));
		double horizontal = Math.hypot(dive.x, dive.z);
		helper.assertTrue(Math.abs(horizontal - 0.12) < 1.0E-9,
				Component.literal("dive horizontal must be exactly 0.12, got " + horizontal));
		helper.assertTrue(dive.y >= -0.1400001 && dive.y < 0.0,
				Component.literal("descent must clamp to -0.14, got " + dive.y));

		Vec3 up = WaterAssist.diveVelocity(new Vec3(0.0, 5.0, 0.0), new Vec3(0.0, 12.0, 0.0));
		helper.assertTrue(Math.abs(up.y - 0.14) < 1.0E-9,
				Component.literal("ascent must clamp to +0.14, got " + up.y));
		helper.succeed();
	}

	// ------------------------------------------------------------------
	// Spec 3B item 5: hazard-safe 360° breakout
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 60)
	public void hazardSafeBreakoutRayCheck(GameTestHelper helper) {
		// Flat stone floor with a lava pocket two blocks east and a
		// missing floor (cliff) one block south of the origin.
		clearArea(helper, 0, 8, 0, 8);
		for (int x = 0; x <= 8; x++) {
			for (int z = 0; z <= 8; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		helper.setBlock(new BlockPos(6, 1, 4), Blocks.LAVA);
		helper.setBlock(new BlockPos(4, 0, 5), Blocks.AIR);

		Vec3 from = Vec3.atCenterOf(helper.absolutePos(new BlockPos(4, 1, 4)));
		Level level = helper.getLevel();

		double east = HazardScanner.escapeRayClearance(level, from, new Vec3(1.0, 0.0, 0.0));
		helper.assertTrue(east < CombatTactics.ESCAPE_RAY_LENGTH,
				Component.literal("the east ray must hit the lava before 3.5 blocks, got " + east));
		double west = HazardScanner.escapeRayClearance(level, from, new Vec3(-1.0, 0.0, 0.0));
		helper.assertTrue(west >= CombatTactics.ESCAPE_RAY_LENGTH,
				Component.literal("the west ray must stay clear for 3.5 blocks, got " + west));
		double south = HazardScanner.escapeRayClearance(level, from, new Vec3(0.0, 0.0, 1.0));
		helper.assertTrue(south < CombatTactics.ESCAPE_RAY_LENGTH,
				Component.literal("a >3-block drop must be strictly rejected, got clearance " + south));

		// widestEscapeAngle keeps only ray-safe directions.
		double[] angles = {0.0, 45.0, -45.0, 90.0, -90.0};
		Vec3 chosen = CombatTactics.widestEscapeAngle(new Vec3(1.0, 0.0, 0.0), angles,
				dir -> HazardScanner.escapeRayClearance(level, from, dir));
		helper.assertFalse(chosen.equals(Vec3.ZERO),
				Component.literal("at least one breakout angle must survive the ray check"));
		helper.assertFalse(chosen.x == 1.0 && chosen.z == 0.0,
				Component.literal("the blocked straight-east candidate must be rejected, got " + chosen));
		Vec3 none = CombatTactics.widestEscapeAngle(new Vec3(1.0, 0.0, 0.0), angles, dir -> 0.0);
		helper.assertTrue(none.equals(Vec3.ZERO),
				Component.literal("all-blocked rays must reject every direction"));
		helper.succeed();
	}

	// ------------------------------------------------------------------
	// Spec 3B item 3: 33 + 36 slot menu
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 60)
	public void menuBindsCompanionAndPlayerSlots(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		CompanionMenu menu = new CompanionMenu(1, player.getInventory(), companion);

		helper.assertTrue(menu.slots.size() == CompanionMenu.COMPANION_SLOT_COUNT + 36,
				Component.literal("menu must bind the companion's 33 slots and the player's 36, got "
						+ menu.slots.size()));

		// Shift-click: companion backpack (menu index 6 = container slot 0)
		// must land in the player's inventory.
		companion.getInventory().setItem(0, new ItemStack(Items.APPLE));
		ItemStack moved = menu.quickMoveStack(player, CompanionMenu.EQUIPMENT_SLOT_COUNT);
		helper.assertFalse(moved.isEmpty(),
				Component.literal("quickMoveStack must move the backpack item"));
		helper.assertTrue(companion.getInventory().getItem(0).isEmpty(),
				Component.literal("the source backpack slot must be empty after the transfer"));
		boolean inPlayer = false;
		for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
			if (player.getInventory().getItem(i).is(Items.APPLE)) {
				inPlayer = true;
			}
		}
		helper.assertTrue(inPlayer,
				Component.literal("the apple must land in the player's 36-slot inventory"));
		helper.succeed();
	}

	// ------------------------------------------------------------------
	// Spec 3B item 3: ground pickup with pickup-delay gating
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 120)
	public void groundPickupWaitsForItemDelay(GameTestHelper helper) {
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		Level level = helper.getLevel();

		Vec3 dropPos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(5, 1, 4)));
		ItemEntity delayed = new ItemEntity(level, dropPos.x, dropPos.y, dropPos.z,
				new ItemStack(Items.IRON_INGOT));
		delayed.setPickUpDelay(200);
		level.addFreshEntity(delayed);

		Vec3 cookiePos = Vec3.atCenterOf(helper.absolutePos(new BlockPos(3, 1, 4)));
		ItemEntity cookie = new ItemEntity(level, cookiePos.x, cookiePos.y, cookiePos.z,
				TestCookie.create());
		level.addFreshEntity(cookie);

		helper.runAfterDelay(30, () -> {
			helper.assertTrue(delayed.isAlive(),
					Component.literal("a delayed item must not be picked up while the delay runs"));
			helper.assertFalse(hasItem(companion, Items.IRON_INGOT),
					Component.literal("the inventory must stay empty while the pickup delay runs"));
			delayed.setPickUpDelay(0);
		});
		helper.runAfterDelay(60, () -> {
			helper.assertTrue(hasItem(companion, Items.IRON_INGOT),
					Component.literal("the drop must be collected once !hasPickUpDelay()"));
			helper.assertFalse(delayed.isAlive(),
					Component.literal("the collected ItemEntity must be gone"));
			helper.assertTrue(cookie.isAlive(),
					Component.literal("TestCookie drops must stay on the ground for the fetch goal"));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// Spec 3B item 6: shield blocking
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 160)
	public void shieldRaisesInsideMeleeRange(GameTestHelper helper) {
		// Blast-escape math: a hot fuse at 2 blocks cannot be outrun —
		// the shield comes up instead (spec 3B item 6).
		helper.assertFalse(CombatTactics.blastEscapeClears(2.0, 0.9F),
				Component.literal("no time to clear the blast at 2 blocks with the fuse at 0.90"));
		helper.assertTrue(CombatTactics.blastEscapeClears(2.0, 0.71F),
				Component.literal("an early fuse still clears the 4-block blast margin"));

		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		companion.getInventory().setItem(CompanionEntity.SLOT_OFFHAND, new ItemStack(Items.SHIELD));
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(6, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);

		// Poll tick by tick: the shield rises while the melee hostile sits
		// inside 2.4 blocks (before the ring kiting opens the gap).
		boolean[] raised = {false};
		int[] polls = {0};
		Runnable[] check = new Runnable[1];
		check[0] = () -> {
			if (companion.isUsingItem()) {
				raised[0] = true;
			}
			if (raised[0]) {
				helper.assertTrue(companion.getDebugTracker().tailText(60).contains("shield up"),
						Component.literal("the shield raise must be recorded, got:\n"
								+ companion.getDebugTracker().tailText(60)));
				helper.succeed();
				return;
			}
			if (++polls[0] > 120) {
				helper.assertTrue(false,
						Component.literal("the shield never went up inside melee range, got:\n"
								+ companion.getDebugTracker().tailText(60)));
				return;
			}
			helper.runAfterDelay(1, check[0]);
		};
		helper.runAfterDelay(2, check[0]);
	}

	// ------------------------------------------------------------------
	// Spec 3B item 6: PvP healing retreat
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 160)
	public void pvpHealingRetreatAndHeal(GameTestHelper helper) {
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		companion.setHealth(10.0F); // 10 / 24 = 42% — below the 50% threshold
		companion.getInventory().setItem(0, new ItemStack(Items.GOLDEN_APPLE));
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 4));
		zombie.setNoAi(true);
		companion.setTarget(zombie);

		double startDistance = companion.distanceTo(zombie);
		// Spec 5B item 9: the golden apple is consumed genuinely over 32
		// ticks, so regeneration lands at ~t33 instead of instantly.
		helper.runAfterDelay(45, () -> {
			String tail = companion.getDebugTracker().tailText(70);
			helper.assertTrue(tail.contains("healing retreat"),
					Component.literal("sub-50% health must trigger the healing retreat, got:\n" + tail));
			helper.assertTrue(companion.hasEffect(MobEffects.REGENERATION),
					Component.literal("the golden apple must be consumed for regeneration"));
			helper.assertTrue(companion.getInventory().getItem(0).isEmpty()
							&& companion.getInventory().getItem(CompanionEntity.SLOT_OFFHAND).isEmpty(),
					Component.literal("the golden apple stack must be consumed"));
			double distance = companion.distanceTo(zombie);
			helper.assertTrue(distance > startDistance && distance >= 3.5,
					Component.literal("the companion must sprint-retreat ~6.5 blocks away (start "
							+ startDistance + ", now " + distance + ")"));
			helper.succeed();
		});
	}

	// ------------------------------------------------------------------
	// Spec 3B item 2: controlled diagonal corner hop
	// ------------------------------------------------------------------

	@GameTest(maxTicks = 150)
	public void diagonalVoidCornerExecutesControlledHop(GameTestHelper helper) {
		// Void corner: start (1,1,1) and goal (2,1,2) have floors, the two
		// orthogonal side cells between them are air — vanilla PathNavigation
		// cannot cut the corner, so ParkourDriver must hop it toward
		// (landing.x + 0.5, landing.z + 0.5).
		clearArea(helper, 0, 4, 0, 4);
		helper.setBlock(new BlockPos(1, 0, 1), Blocks.STONE);
		helper.setBlock(new BlockPos(2, 0, 2), Blocks.STONE);

		BlockPos startFeet = helper.absolutePos(new BlockPos(1, 1, 1));
		BlockPos goalFeet = helper.absolutePos(new BlockPos(2, 1, 2));
		List<ParkourPlanner.Step> steps = ParkourPlanner.plan(helper.getLevel(),
				startFeet, goalFeet, 24);
		helper.assertTrue(steps != null && steps.size() == 1,
				Component.literal("planner must route the diagonal directly, got " + steps));
		helper.assertFalse(steps.get(0).jump(),
				Component.literal("a flat corner cut must be a walk edge, not a jump"));

		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION,
				new BlockPos(1, 1, 1));
		boolean[] hopped = {false};
		int[] attempts = {0};
		Runnable[] drive = new Runnable[1];
		drive[0] = () -> {
			if (companion.getDebugTracker().tailText(40).contains("diagonal corner hop")) {
				hopped[0] = true;
			}
			ParkourDriver.execute(companion, goalFeet, 1.0, companion.getDebugTracker());
			boolean arrived = companion.onGround()
					&& companion.position().distanceTo(Vec3.atCenterOf(goalFeet)) < 1.2;
			if (arrived && hopped[0]) {
				helper.succeed();
				return;
			}
			if (++attempts[0] >= 70) {
				helper.assertTrue(false,
						Component.literal("companion never hopped the void corner (hopped="
								+ hopped[0] + ", arrived=" + arrived + ", pos="
								+ companion.position() + "), got:\n"
								+ companion.getDebugTracker().tailText(40)));
				return;
			}
			helper.runAfterDelay(2, drive[0]);
		};
		helper.runAfterDelay(3, drive[0]);
	}

	// ------------------------------------------------------------------

	private static boolean hasItem(CompanionEntity companion, Item item) {
		for (int i = 0; i < companion.getInventory().getContainerSize(); i++) {
			if (companion.getInventory().getItem(i).is(item)) {
				return true;
			}
		}
		return false;
	}

	private static void clearArea(GameTestHelper helper, int minX, int maxX, int minZ, int maxZ) {
		for (int x = minX; x <= maxX; x++) {
			for (int z = minZ; z <= maxZ; z++) {
				for (int y = -1; y <= 9; y++) {
					helper.setBlock(new BlockPos(x, y, z), Blocks.AIR);
				}
			}
		}
	}
}
