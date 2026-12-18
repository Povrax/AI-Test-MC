package com.povrax.aicompanion.ai.locomotion;

import java.util.List;

import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.entity.CompanionEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Executes parkour routes for the follow and fetch goals: plans with
 * {@link ParkourPlanner} when vanilla pathfinding reports "no path", then walks
 * waypoint by waypoint, launching momentum hops across jump edges and
 * abandoning stuck routes after a watchdog timeout.
 */
public final class ParkourDriver {
	/** Result of one execution tick. */
	public enum Result {
		/** The route is still being followed. */
		IN_PROGRESS,
		/** The destination was reached (or was never blocked). */
		ARRIVED,
		/** No route exists right now (vanilla pathing also failed). */
		FAILED
	}

	/** Replan when the destination moved more than this many blocks (Chebyshev). */
	private static final int REPLAN_DISTANCE = 2;
	/** Abandon a route that has not advanced for this many ticks. */
	private static final int STUCK_TIMEOUT = 120;
	/** Minimum ticks between failed plan attempts (avoids A* spam). */
	/** Phase 5 (spec 5A item 1): failed plans wait 60 ticks before retrying. */
	private static final int RETRY_COOLDOWN = 60;
	/** A jump edge is at most this far away horizontally. */
	private static final double MAX_JUMP_DISTANCE = 5.0;
	/** A step-up hop node sits adjacent (one block centre-to-centre ≈ 1.0). */
	private static final double STEP_UP_MAX_DISTANCE = 1.6;
	/** Arrival tolerance around a waypoint centre. */
	private static final double ARRIVE_DISTANCE = 1.0;
	private static final double ARRIVE_VERTICAL = 1.2;

	private ParkourDriver() {
	}

	/**
	 * Drives the companion toward {@code destination} (feet-level block):
	 * executes the active route, or plans a new one when vanilla pathing has
	 * already failed. Callers invoke this only after {@code navigation.moveTo}
	 * returned false, or while a route is active.
	 */
	public static Result execute(CompanionEntity companion, BlockPos destination, double speed,
			CompanionDebugTracker tracker) {
		int tick = companion.tickCount;
		ParkourRoute route = companion.getParkourRoute();

		if (route != null && needsReplan(route, destination)) {
			companion.setParkourRoute(null);
			route = null;
		}

		if (route == null) {
			if (tick < companion.getParkourRetryUntil()) {
				return Result.FAILED;
			}
			List<ParkourPlanner.Step> steps = ParkourPlanner.plan(
					companion.level(), companion.blockPosition(), destination, ParkourPlanner.RADIUS);
			if (steps == null) {
				companion.setParkourRetryUntil(tick + RETRY_COOLDOWN);
				return Result.FAILED;
			}
			if (steps.isEmpty()) {
				return Result.ARRIVED;
			}
			route = new ParkourRoute(destination, steps, tick);
			companion.setParkourRoute(route);
			tracker.record(tick, "parkour",
					"route planned: " + steps.size() + " steps -> " + destination.toShortString());
		}

		if (tick - route.getLastAdvanceTick() > STUCK_TIMEOUT) {
			companion.setParkourRoute(null);
			companion.setParkourRetryUntil(tick + RETRY_COOLDOWN);
			tracker.record(tick, "parkour", "route abandoned (stuck)");
			return Result.FAILED;
		}

		return followRoute(companion, route, speed, tracker, tick);
	}

	private static Result followRoute(CompanionEntity companion, ParkourRoute route, double speed,
			CompanionDebugTracker tracker, int tick) {
		ParkourPlanner.Step step = route.current();
		BlockPos node = step.pos();
		Vec3 centre = new Vec3(node.getX() + 0.5, node.getY(), node.getZ() + 0.5);
		Vec3 self = companion.position();
		double horizontal = Math.hypot(centre.x - self.x, centre.z - self.z);
		double vertical = centre.y - self.y;

		if (horizontal <= ARRIVE_DISTANCE && vertical <= 0.5 && vertical >= -ARRIVE_VERTICAL) {
			// The upper bound of 0.5 matters: a +1 step-up node one block above
			// must NOT count as arrived while the companion still stands below
			// it — it has to jump first.
			route.advance(tick);
			tracker.record(tick, "parkour",
					"step " + route.getIndex() + "/" + route.size() + " reached");
			if (route.isDone()) {
				companion.setParkourRoute(null);
				return Result.ARRIVED;
			}
			step = route.current();
			centre = new Vec3(step.pos().getX() + 0.5, step.pos().getY(), step.pos().getZ() + 0.5);
			horizontal = Math.hypot(centre.x - self.x, centre.z - self.z);
		}

		if (!companion.onGround()) {
			// Wait for the landing (the locomotion layer applies the brake).
			return Result.IN_PROGRESS;
		}

		if (step.jump()) {
			if (horizontal > MAX_JUMP_DISTANCE) {
				// Beyond jump reach: let vanilla pathing try, then give up.
				if (route.moveDue(tick) && !companion.getNavigation().moveTo(centre.x, centre.y, centre.z, speed)) {
					route.markMoved(tick);
					companion.setParkourRoute(null);
					companion.setParkourRetryUntil(tick + RETRY_COOLDOWN);
					return Result.FAILED;
				}
				route.markMoved(tick);
				return Result.IN_PROGRESS;
			}
			if (companion.canLaunchParkour()) {
				Vec3 heading = new Vec3(centre.x - self.x, 0.0, centre.z - self.z).normalize();
				// A planner step-up node sits exactly one block up and right
				// next to the companion: hop it with no air boost and no
				// landing brake so momentum survives onto the ledge. Real gap
				// jumps (two blocks and beyond) keep the boosted, braked
				// launch — braking only ever belongs to gaps of >= 1 block.
				boolean stepUp = node.getY() - self.y > 0.5 && horizontal <= STEP_UP_MAX_DISTANCE;
				if (stepUp) {
					companion.launchParkourStepUp(heading);
					tracker.record(tick, "parkour", "step-up hop -> " + node.toShortString());
				} else {
					// Scale the launch to the gap the planner edge spans:
					// 0.24 for one block, 0.32 for two, 0.40 for three.
					// A jump that RISES onto a platform is the ascending
					// variant (spec item 3): 0.52 vertical impulse with a
					// 0.32 horizontal floor.
					boolean ascending = node.getY() - self.y > 0.5;
					companion.launchParkourJump(heading,
							CompanionLocomotion.estimateGapLength(horizontal), ascending);
					tracker.record(tick, "parkour",
							(ascending ? "ascending jump -> " : "gap jump -> ") + node.toShortString());
				}
			}
			return Result.IN_PROGRESS;
		}

		// Diagonal corner-cut hop (spec 3B item 2): vanilla PathNavigation
		// refuses to cut a diagonal corner whose orthogonal side cells are
		// air/drops, so a controlled hop carries the companion across
		// toward the landing centre (node.x + 0.5, node.z + 0.5).
		if (isAdjacentDiagonalStep(companion, node) && companion.canLaunchParkour()
				&& !cornerCutWalkable(companion.level(), companion.blockPosition(), node)) {
			Vec3 hopHeading = new Vec3(centre.x - self.x, 0.0, centre.z - self.z);
			double headingLength = hopHeading.length();
			if (headingLength > 1.0E-4) {
				hopHeading = hopHeading.scale(1.0 / headingLength);
				companion.launchParkourStepUp(hopHeading);
				route.markMoved(tick);
				tracker.record(tick, "parkour",
						"diagonal corner hop -> " + node.toShortString());
				return Result.IN_PROGRESS;
			}
		}

		// Walk step: follow the waypoint with a light recalc rhythm.
		if (route.moveDue(tick) || companion.getNavigation().isDone()) {
			route.markMoved(tick);
			if (!companion.getNavigation().moveTo(centre.x, centre.y, centre.z, speed)) {
				companion.setParkourRoute(null);
				companion.setParkourRetryUntil(tick + RETRY_COOLDOWN);
				tracker.record(tick, "parkour", "walk step blocked -> " + node.toShortString());
				return Result.FAILED;
			}
		}
		return Result.IN_PROGRESS;
	}

	/**
	 * True when the waypoint sits on the diagonal neighbour cell
	 * (|dx| == |dz| == 1) of the companion's feet block — the only case
	 * where vanilla corner-cutting applies (spec 3B item 2).
	 */
	private static boolean isAdjacentDiagonalStep(CompanionEntity companion, BlockPos node) {
		BlockPos feet = companion.blockPosition();
		int dx = node.getX() - feet.getX();
		int dz = node.getZ() - feet.getZ();
		return Math.abs(dx) == 1 && Math.abs(dz) == 1
				&& Math.abs(node.getY() - feet.getY()) <= 1;
	}

	/**
	 * True when BOTH orthogonal side cells of the corner cut have a safe
	 * floor and two blocks of passability — only then can vanilla walk the
	 * diagonal itself; otherwise the controlled hop takes over.
	 */
	private static boolean cornerCutWalkable(Level level, BlockPos from, BlockPos node) {
		int dx = Integer.signum(node.getX() - from.getX());
		int dz = Integer.signum(node.getZ() - from.getZ());
		BlockPos sideA = new BlockPos(from.getX() + dx, from.getY(), from.getZ());
		BlockPos sideB = new BlockPos(from.getX(), from.getY(), from.getZ() + dz);
		return isWalkableCornerCell(level, sideA) && isWalkableCornerCell(level, sideB);
	}

	private static boolean isWalkableCornerCell(Level level, BlockPos cell) {
		return HazardScanner.isSafeFloor(level, cell.below())
				&& HazardScanner.isPassable(level, cell)
				&& HazardScanner.isPassable(level, cell.above());
	}

	private static boolean needsReplan(ParkourRoute route, BlockPos destination) {
		BlockPos goal = route.getGoal();
		return Math.max(Math.abs(goal.getX() - destination.getX()), Math.abs(goal.getZ() - destination.getZ()))
				> REPLAN_DISTANCE
				|| Math.abs(goal.getY() - destination.getY()) > 4;
	}
}
