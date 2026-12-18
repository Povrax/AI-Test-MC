package com.povrax.aicompanion.gametest;

import java.util.List;

import com.povrax.aicompanion.ai.locomotion.CompanionLocomotion;
import com.povrax.aicompanion.ai.locomotion.ParkourPlanner;
import com.povrax.aicompanion.entity.CompanionEmote;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.entity.CompanionFoodData;
import com.povrax.aicompanion.registry.ModEntities;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import net.fabricmc.fabric.api.gametest.v1.GameTest;

/**
 * Phase 3A / Part A game tests (spec items 1-9): strict sit/stand sync,
 * diagonal corner routing, gap-scaled air boosts, the lava/fire edge brake,
 * low-oxygen ascent, deep-target disengage, monster aggro onto companions,
 * equipment attribute application and the hunger system.
 */
public final class CompanionSurvivalGameTest {
	private static final BlockPos SPAWN_POS = new BlockPos(4, 1, 4);

	@GameTest(maxTicks = 60)
	public void strictSitStandStateSync(GameTestHelper helper) {
		// Strict sit/stand sync (spec item 1): ordering a sit must flip the
		// render state, the pose and stop navigation immediately; standing
		// must stop the emote and return to Pose.STANDING right away.
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		helper.assertTrue(companion.getPose() == Pose.STANDING,
				Component.literal("a fresh companion must start standing"));

		companion.playEmote(CompanionEmote.SIT_DOWN);
		companion.setOrderedToSit(true);
		helper.assertTrue(companion.isSeated(),
				Component.literal("isSeated must be true while ordered to sit"));
		helper.assertTrue(companion.getPose() == Pose.SITTING,
				Component.literal("ordering a sit must apply Pose.SITTING, got " + companion.getPose()));
		helper.assertTrue(companion.getNavigation().isDone(),
				Component.literal("ordering a sit must stop navigation immediately"));

		companion.setOrderedToSit(false);
		helper.assertFalse(companion.isSeated(),
				Component.literal("isSeated must be false once the order clears"));
		helper.assertTrue(companion.getPose() == Pose.STANDING,
				Component.literal("standing up must apply Pose.STANDING, got " + companion.getPose()));
		helper.assertTrue(companion.getEmote() == CompanionEmote.NONE,
				Component.literal("standing up must stop the emote immediately, got "
						+ companion.getEmote()));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void diagonalCornerCutRoutesAcrossVoidCorners(GameTestHelper helper) {
		// Diagonal corner edges (spec item 2): two platforms that touch only
		// at one corner — both orthogonal side cells are air — must still
		// route corner-to-corner when the diagonal landing has a safe floor
		// and passable headroom.
		clearArea(helper, 0, 5, 0, 5);
		// Platform A: x0..1, z0..1 (floor top y1).
		for (int x = 0; x <= 1; x++) {
			for (int z = 0; z <= 1; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		// Platform B: x2..3, z2..3 — diagonally corner-adjacent to A.
		for (int x = 2; x <= 3; x++) {
			for (int z = 2; z <= 3; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		// The orthogonal side cells must stay void (spec item 2).
		helper.assertTrue(helper.getBlockState(new BlockPos(2, 0, 0)).isAir()
						&& helper.getBlockState(new BlockPos(0, 0, 2)).isAir(),
				Component.literal("the orthogonal side cells must be air for a true corner cut"));

		BlockPos start = helper.absolutePos(new BlockPos(0, 1, 0));
		BlockPos goal = helper.absolutePos(new BlockPos(2, 1, 2));
		List<ParkourPlanner.Step> steps = ParkourPlanner.plan(helper.getLevel(), start, goal, 24);
		helper.assertTrue(steps != null && steps.size() >= 2,
				Component.literal("the corner-cut route must be planned, got "
						+ (steps == null ? "null" : steps.toString())));
		helper.assertTrue(steps.get(steps.size() - 1).pos().equals(goal),
				Component.literal("the final step must reach the goal, got "
						+ steps.get(steps.size() - 1)));
		int diagonalCuts = 0;
		for (ParkourPlanner.Step step : steps) {
			BlockPos pos = step.pos();
			int offsetX = Math.abs(pos.getX() - start.getX());
			int offsetZ = Math.abs(pos.getZ() - start.getZ());
			if (!step.jump() && offsetX == offsetZ && offsetX >= 1
					&& pos.getY() == start.getY()) {
				diagonalCuts++;
			}
		}
		helper.assertTrue(diagonalCuts >= 2,
				Component.literal("the route needs at least two diagonal corner cuts, got " + steps));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void oneBlockAirBoostTicks(GameTestHelper helper) {
		// Air-boost scaling (spec item 2): 5 / 10 / 14 boost ticks for gaps
		// of 1 / 2 / 3 blocks so a one-block jump can never become a
		// two-block jump.
		helper.assertTrue(CompanionLocomotion.airBoostTicksFor(1) == 5,
				Component.literal("a 1-block gap must get 5 air-boost ticks, got "
						+ CompanionLocomotion.airBoostTicksFor(1)));
		helper.assertTrue(CompanionLocomotion.airBoostTicksFor(2) == 10,
				Component.literal("a 2-block gap must get 10 air-boost ticks, got "
						+ CompanionLocomotion.airBoostTicksFor(2)));
		helper.assertTrue(CompanionLocomotion.airBoostTicksFor(3) == 14,
				Component.literal("a 3-block gap must get 14 air-boost ticks, got "
						+ CompanionLocomotion.airBoostTicksFor(3)));
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void lavaEdgeBrakeStopsVelocityIntoFire(GameTestHelper helper) {
		// Lava/fire edge brake (spec item 3): velocity projecting into a
		// LAVA/FIRE block within 0.6 ahead is damped ×0.1 with the
		// toward-the-face component zeroed; corridors are exempt.
		// Pure math first.
		Vec3 headOn = CompanionLocomotion.dampTowardHazard(new Vec3(0.3, 0.12, 0.0), 1.0, 0.0);
		helper.assertTrue(headOn.x == 0.0 && headOn.z == 0.0,
				Component.literal("velocity straight at the face must be zeroed, got " + headOn));
		helper.assertTrue(headOn.y == 0.12,
				Component.literal("the brake must not touch vertical velocity, got " + headOn));
		Vec3 lateral = CompanionLocomotion.dampTowardHazard(new Vec3(0.0, 0.0, 0.4), 1.0, 0.0);
		helper.assertTrue(Math.abs(lateral.z - 0.04) < 1.0E-9,
				Component.literal("perpendicular velocity must only be damped ×0.1, got " + lateral));

		// Live wiring: walking into an open lava pocket (no corridor).
		// The companion spawns at x≈4.5, so a probe 0.6 ahead lands in the
		// lava block at x=5 immediately.
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, SPAWN_POS);
		helper.setBlock(new BlockPos(5, 1, 4), Blocks.LAVA);
		companion.setDeltaMovement(0.3, 0.0, 0.0);
		helper.runAfterDelay(3, () -> {
			double vx = companion.getDeltaMovement().x;
			helper.assertTrue(vx < 0.05,
					Component.literal("the edge brake must kill velocity into the lava, got vx=" + vx));
			helper.assertTrue(companion.getDebugTracker().tailText(20).contains("edge brake"),
					Component.literal("the brake must be recorded, got:\n"
							+ companion.getDebugTracker().tailText(20)));
			helper.succeed();
		});
	}

	@GameTest(maxTicks = 160)
	public void lowOxygenAscentSwimsUpForAir(GameTestHelper helper) {
		// Low-oxygen ascent (spec item 4): below 90 air the dive is
		// cancelled and the companion swims up at the vanilla vertical
		// swim cap (0.14, spec 3B item 5) until 240 air.
		for (int x = 2; x <= 6; x++) {
			for (int z = 2; z <= 6; z++) {
				for (int y = 1; y <= 6; y++) {
					helper.setBlock(new BlockPos(x, y, z), Blocks.WATER);
				}
			}
		}
		CompanionEntity companion = helper.spawnWithNoFreeWill(ModEntities.COMPANION, new BlockPos(4, 2, 4));
		companion.setAirSupply(10);
		helper.runAfterDelay(5, () -> {
			double vy = companion.getDeltaMovement().y;
			helper.assertTrue(vy >= 0.13 && vy <= 0.145,
					Component.literal("a breathless companion must swim up at the vanilla 0.14 cap, got vy=" + vy));
			helper.assertTrue(companion.getDebugTracker().tailText(20).contains("low oxygen"),
					Component.literal("the ascent must be recorded, got:\n"
							+ companion.getDebugTracker().tailText(20)));
		});
		helper.runAfterDelay(120, () -> {
			helper.assertTrue(companion.getY() >= 3.0,
					Component.literal("the companion must reach the surface, got y=" + companion.getY()));
			helper.assertTrue(companion.getAirSupply() > 10,
					Component.literal("air must recover at the surface, got " + companion.getAirSupply()));
			helper.succeed();
		});
	}

	@GameTest(maxTicks = 120)
	public void deepTargetDisengagesWithoutSurfaceThreat(GameTestHelper helper) {
		// Deep-target disengage (spec item 4): a target 3.5+ below the
		// companion with no surface threat inside 5.0 is dropped with a
		// "deep target ignored" record, then the 70/30 shore roll runs.
		for (int x = 2; x <= 6; x++) {
			for (int z = 2; z <= 6; z++) {
				for (int y = 1; y <= 6; y++) {
					helper.setBlock(new BlockPos(x, y, z), Blocks.WATER);
				}
			}
		}
		// Dry island for the 70% shore roll to find.
		helper.setBlock(new BlockPos(1, 4, 1), Blocks.STONE);

		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(4, 6, 4));
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(4, 1, 4));
		companion.setTarget(zombie);
		helper.runAfterDelay(8, () -> {
			String tail = companion.getDebugTracker().tailText(40);
			helper.assertTrue(tail.contains("deep target ignored — not a threat"),
					Component.literal("the deep target must be dropped and recorded, got:\n" + tail));
			helper.assertTrue(tail.contains("shore") || treading(tail),
					Component.literal("the 70/30 roll must run after the disengage, got:\n" + tail));
			helper.succeed();
		});
	}

	private static boolean treading(String tail) {
		return tail.contains("treading");
	}

	@GameTest(maxTicks = 80)
	public void hostileMobTargetsCompanions(GameTestHelper helper) {
		// Spec item 7: the ENTITY_LOAD listener gives every monster a
		// NearestAttackableTargetGoal for companions, so zombies aggro the
		// buddy the way they aggro players.
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, new BlockPos(4, 1, 4));
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(7, 1, 4));
		helper.runAfterDelay(40, () -> {
			helper.assertTrue(zombie.getTarget() == companion,
					Component.literal("the zombie must target the companion, got "
							+ (zombie.getTarget() == null ? "null" : zombie.getTarget().getName().getString())));
			helper.succeed();
		});
	}

	@GameTest(maxTicks = 60)
	public void equipmentAppliesArmorAndWeaponStats(GameTestHelper helper) {
		// Equipment/armor stat application (spec item 8): armor slots feed
		// ARMOR / ARMOR_TOUGHNESS, the main hand feeds ATTACK_DAMAGE, and
		// the native equipment slots mirror the gear for rendering.
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		double baseArmor = companion.getAttributeValue(Attributes.ARMOR);
		double baseDamage = companion.getAttributeValue(Attributes.ATTACK_DAMAGE);

		ItemStack chestplate = new ItemStack(Items.IRON_CHESTPLATE);
		ItemStack sword = new ItemStack(Items.DIAMOND_SWORD);
		double[] chestArmor = new double[1];
		chestplate.forEachModifier(EquipmentSlot.CHEST, (attribute, modifier) -> {
			if (attribute.equals(Attributes.ARMOR)) {
				chestArmor[0] += modifier.amount();
			}
		});
		double[] swordDamage = new double[1];
		sword.forEachModifier(EquipmentSlot.MAINHAND, (attribute, modifier) -> {
			if (attribute.equals(Attributes.ATTACK_DAMAGE)) {
				swordDamage[0] += modifier.amount();
			}
		});
		companion.getInventory().setItem(CompanionEntity.SLOT_CHEST, chestplate);
		companion.getInventory().setItem(CompanionEntity.SLOT_MAINHAND, sword);
		helper.assertTrue(companion.getAttributeValue(Attributes.ARMOR) == baseArmor + chestArmor[0]
						&& chestArmor[0] > 0.0,
				Component.literal("the chestplate must add its armor value, expected "
						+ (baseArmor + chestArmor[0]) + ", got "
						+ companion.getAttributeValue(Attributes.ARMOR)));
		helper.assertTrue(companion.getAttributeValue(Attributes.ATTACK_DAMAGE) == baseDamage + swordDamage[0]
						&& swordDamage[0] > 0.0,
				Component.literal("the sword must add its attack damage, expected "
						+ (baseDamage + swordDamage[0]) + ", got "
						+ companion.getAttributeValue(Attributes.ATTACK_DAMAGE)));
		helper.assertTrue(companion.getItemBySlot(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE),
				Component.literal("the native chest slot must mirror the chestplate for rendering"));
		helper.assertTrue(companion.getItemBySlot(EquipmentSlot.MAINHAND).is(Items.DIAMOND_SWORD),
				Component.literal("the native main hand must mirror the sword for rendering"));

		companion.getInventory().setItem(CompanionEntity.SLOT_CHEST, ItemStack.EMPTY);
		companion.getInventory().setItem(CompanionEntity.SLOT_MAINHAND, ItemStack.EMPTY);
		helper.assertTrue(companion.getAttributeValue(Attributes.ARMOR) == baseArmor,
				Component.literal("removing the chestplate must restore the base armor"));
		helper.assertTrue(companion.getAttributeValue(Attributes.ATTACK_DAMAGE) == baseDamage,
				Component.literal("removing the sword must restore the base attack damage"));
		helper.succeed();
	}

	@GameTest(maxTicks = 300)
	public void hungerConsumesAndRegenerates(GameTestHelper helper) {
		// Hunger (spec item 9): exhaustion drains the food level, the
		// companion auto-eats from the backpack at <= 14, regeneration
		// heals at >= 18 food and starvation never drops below 1.0F.
		CompanionEntity companion = helper.spawn(ModEntities.COMPANION, SPAWN_POS);
		CompanionFoodData food = companion.getFoodData();
		food.setSaturation(0.0F);
		food.setFoodLevel(20);

		// Consumption: exhaustion past 4 drops the food level by one.
		food.addExhaustion(4.5F);
		food.drainExhaustion(helper.getLevel().getDifficulty());
		helper.assertTrue(food.getFoodLevel() == 19,
				Component.literal("exhaustion past 4.0 must drop food to 19, got " + food.getFoodLevel()));

		// Auto-eat from the backpack at <= 14 — spec 5B item 9: a genuine
		// 32-tick off-hand consumption, not an instant stat bump.
		food.setFoodLevel(10);
		companion.getInventory().setItem(0, new ItemStack(Items.COOKIE));
		helper.assertTrue(food.autoEat(companion),
				Component.literal("a hungry companion must auto-eat from the backpack"));
		helper.assertTrue(companion.isUsingItem(),
				Component.literal("auto-eat must start a real off-hand consumption"));
		helper.assertTrue(companion.getInventory().getItem(0).isEmpty(),
				Component.literal("the cookie must move out of the backpack while eating"));
		double[] foodAfterEat = {10.0D};
		Runnable[] eatCheck = new Runnable[1];
		eatCheck[0] = () -> {
			if (companion.isUsingItem()) {
				helper.runAfterDelay(4, eatCheck[0]);
				return;
			}
			foodAfterEat[0] = food.getFoodLevel();
			helper.assertTrue(foodAfterEat[0] > 10,
					Component.literal("the completed consumption must restore food, got "
							+ foodAfterEat[0]));
			// The test's original succeed() still runs after the
			// regeneration / starvation phases below.
		};
		helper.runAfterDelay(40, eatCheck[0]);

		// Regeneration at >= 18 food.
		food.setFoodLevel(20);
		food.setSaturation(0.0F);
		companion.setHealth(10.0F);
		helper.runAfterDelay(95, () -> {
			helper.assertTrue(companion.getHealth() > 10.0F,
					Component.literal("food >= 18 must regenerate health, got " + companion.getHealth()));

			// Starvation at 0 food, floored at 1.0F health.
			food.setFoodLevel(0);
			companion.setHealth(3.0F);
			helper.runAfterDelay(95, () -> {
				helper.assertTrue(companion.getHealth() < 3.0F,
						Component.literal("starvation must damage at 0 food, got " + companion.getHealth()));
				helper.assertTrue(companion.getHealth() >= 1.0F,
						Component.literal("starvation must never drop below 1.0F, got "
								+ companion.getHealth()));
				helper.succeed();
			});
		});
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
