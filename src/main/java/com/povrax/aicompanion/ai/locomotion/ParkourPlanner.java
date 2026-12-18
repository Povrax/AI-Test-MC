package com.povrax.aicompanion.ai.locomotion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Multi-hop 3D parkour planner: an A* search over a 24-block radius grid that
 * treats one-to-three block horizontal gaps (and hazard gaps such as lava) with
 * at most {@code +1} height gain as valid jump edges, and drops of up to three
 * blocks as valid walk-down edges. Used only when vanilla {@code PathNavigation}
 * reports "no path", so ordinary movement stays fully vanilla.
 *
 * <p>Hazard blocks themselves act as impassable walls; safe floor nodes next
 * to them (1-block lava/cactus corridors) stay walkable at a
 * {@link #HAZARD_PROXIMITY_COST} penalty, and every landing must have two
 * blocks of clearance above it.
 */
public final class ParkourPlanner {
	/** Planning radius around the goal, in blocks. */
	public static final int RADIUS = 24;
	/** Hard cap on A* expansions so a plan never stalls a tick. */
	public static final int MAX_EXPANSIONS = 3500;
	/** Phase 5 TPS guard (spec 5A item 1): wall-clock budget for one {@code plan()} call. */
	public static final long PLAN_BUDGET_NANOS = 2_000_000L;
	/** Vertical span (relative to the goal) the search may wander through. */
	private static final int MAX_Y_SPAN = 8;
	/** A jump edge spans this many blocks of horizontal gap (1–3) plus the landing. */
	private static final int MAX_JUMP_OFFSET = 4;
	/**
	 * Extra A* cost for a node inside the hazard clearance buffer. A 1-block
	 * corridor floor sits 0.5 blocks from the side lava/cactus — walkable,
	 * but always a last resort compared with an equally long open route.
	 */
	public static final double HAZARD_PROXIMITY_COST = 6.0;

	/** One waypoint of a computed route; {@code jump} marks edges needing a parkour hop. */
	public record Step(BlockPos pos, boolean jump) {
	}

	private ParkourPlanner() {
	}

	/**
	 * Plans a route from {@code startFeet} to {@code goalFeet} (both feet-level
	 * positions). Returns the steps excluding the start, an empty list when
	 * already at the goal, or {@code null} when no route exists within bounds.
	 */
	public static List<Step> plan(Level level, BlockPos startFeet, BlockPos goalFeet, int radius) {
		if (startFeet.equals(goalFeet)) {
			return List.of();
		}
		if (chebyshev(startFeet, goalFeet) > radius) {
			return null;
		}

		PriorityQueue<Frame> open = new PriorityQueue<>(Comparator.comparingDouble(frame -> frame.f));
		Map<BlockPos, Frame> best = new HashMap<>();
		Set<BlockPos> closed = new HashSet<>();
		Frame start = new Frame(startFeet, 0.0, heuristic(startFeet, goalFeet), null, false);
		open.add(start);
		best.put(startFeet, start);

		Frame goalFrame = null;
		int expansions = 0;
		long budgetDeadline = System.nanoTime() + PLAN_BUDGET_NANOS;
		while (!open.isEmpty() && expansions < MAX_EXPANSIONS && System.nanoTime() < budgetDeadline) {
			Frame current = open.poll();
			if (closed.contains(current.pos)) {
				continue;
			}
			closed.add(current.pos);
			expansions++;
			if (current.pos.equals(goalFeet)) {
				goalFrame = current;
				break;
			}
			for (Edge edge : edges(level, current.pos, goalFeet, radius)) {
				if (closed.contains(edge.to())) {
					continue;
				}
				double g = current.g + edge.cost();
				Frame existing = best.get(edge.to());
				if (existing == null || g < existing.g) {
					Frame next = new Frame(edge.to(), g, g + heuristic(edge.to(), goalFeet), current, edge.jump());
					best.put(edge.to(), next);
					open.add(next);
				}
			}
		}
		long spent = System.nanoTime() - (budgetDeadline - PLAN_BUDGET_NANOS);
		if (goalFrame == null) {
			System.out.println("[plan-debug] null expansions=" + expansions
					+ " spentNs=" + spent + " open=" + open.size()
					+ " start=" + startFeet + " goal=" + goalFeet);
			return null;
		}
		List<Step> result = reconstruct(goalFrame);
		System.out.println("[plan-debug] ok steps=" + result.size()
				+ " expansions=" + expansions + " spentNs=" + spent);
		return result;
	}

	// ------------------------------------------------------------------
	// Search internals
	// ------------------------------------------------------------------

	private record Edge(BlockPos to, double cost, boolean jump) {
	}

	private static final class Frame {
		final BlockPos pos;
		final double g;
		final double f;
		final Frame parent;
		final boolean viaJump;

		Frame(BlockPos pos, double g, double f, Frame parent, boolean viaJump) {
			this.pos = pos;
			this.g = g;
			this.f = f;
			this.parent = parent;
			this.viaJump = viaJump;
		}
	}

	private static List<Step> reconstruct(Frame goalFrame) {
		List<Frame> chain = new ArrayList<>();
		for (Frame frame = goalFrame; frame != null; frame = frame.parent) {
			chain.add(frame);
		}
		Collections.reverse(chain);
		List<Step> steps = new ArrayList<>(chain.size());
		for (int i = 1; i < chain.size(); i++) {
			steps.add(new Step(chain.get(i).pos, chain.get(i).viaJump));
		}
		return steps;
	}

	private static List<Edge> edges(Level level, BlockPos from, BlockPos goal, int radius) {
		List<Edge> result = new ArrayList<>(64);
		// Actual walking surface under the start node. Integer Ys lie on
		// floors whose top is below a full block (dirt paths 0.9375, slabs,
		// snow layers): there the feet block itself is solid, and a Y-based
		// comparison misreads flat ground as an unwalkable +1 step-up — the
		// planner then reported "no path" on ordinary terrain.
		Double fromTop = HazardScanner.floorTop(level, from, from.getY());
		if (fromTop == null) {
			return result;
		}

		// Walk edges: 8 neighbours, flat or down only (drops ≤ 3 come from the
		// floor-scan depth). Step-ups above the vanilla step height are
		// physically impossible to walk, so they become jump edges below.
		//
		// Diagonal corner-to-corner moves (|dx| == |dz| == 1, gain == 0) are
		// allowed even when the two orthogonal side cells are air/drops
		// (spec item 2): only the diagonal landing itself needs a safe floor
		// and passable headroom — corner cuts across void corners must route.
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				if (dx == 0 && dz == 0) {
					continue;
				}
				BlockPos column = from.offset(dx, 0, dz);
				Integer floorY = findSafeFloor(level, column, from.getY());
				if (floorY == null) {
					continue;
				}
				BlockPos node = new BlockPos(column.getX(), floorY + 1, column.getZ());
				double nodeTop = HazardScanner.floorTopAt(level, new BlockPos(column.getX(), floorY, column.getZ()));
				if (nodeTop - fromTop > HazardScanner.STEP_HEIGHT + 1.0E-6) {
					// Genuine step-up: handled by the jump edges below.
					continue;
				}
				if (!inBounds(node, goal, radius) || !isWalkableNode(level, node)) {
					continue;
				}
				double cost = 1.0 + Math.abs(nodeTop - fromTop) * 0.5
						+ hazardProximityCost(level, node);
				result.add(new Edge(node, cost, false));
			}
		}

		// Jump edges: landings up to 4 blocks away in ANY direction — positive
		// AND negative X/Z (gaps behind the companion, e.g. a westbound run)
		// and non-square diagonals like (+2, +1) between floating islands. The
		// bounding rectangle between start and landing must be floorless so the
		// jump never skips a walkable shortcut. Gains are capped at +1; drops
		// come from the floor-scan depth (≤ 3).
		for (int offsetX = -MAX_JUMP_OFFSET; offsetX <= MAX_JUMP_OFFSET; offsetX++) {
			for (int offsetZ = -MAX_JUMP_OFFSET; offsetZ <= MAX_JUMP_OFFSET; offsetZ++) {
				if (offsetX == 0 && offsetZ == 0) {
					continue;
				}
				int span = Math.max(Math.abs(offsetX), Math.abs(offsetZ));
				BlockPos column = from.offset(offsetX, 0, offsetZ);
				Integer floorY = findSafeFloor(level, column, from.getY());
				if (floorY == null) {
					continue;
				}
				BlockPos landing = new BlockPos(column.getX(), floorY + 1, column.getZ());
				double landingTop = HazardScanner.floorTopAt(level,
						new BlockPos(column.getX(), floorY, column.getZ()));
				double gain = landingTop - fromTop;
				if (gain > HazardScanner.MAX_LANDING_RISE + 1.0E-6) {
					continue;
				}
				if (span == 1 && Math.abs(gain - HazardScanner.MAX_LANDING_RISE) > 1.0E-6) {
					// Adjacent columns that are flat or lower are walk edges.
					continue;
				}
				// Only real jumps need a floorless rectangle: an adjacent
				// (span 1) +1 step-up hops in place — diagonal neighbours
				// around a roof or spiral staircase normally have floors in
				// the corner cells, which must not veto the edge.
				if (span >= 2 && !rectangleIsFloorless(level, from, offsetX, offsetZ)) {
					continue;
				}
				if (!inBounds(landing, goal, radius) || !isWalkableNode(level, landing)) {
					continue;
				}
				// Safe-landing contract: jumps never LAND inside the hazard
				// clearance buffer (a 3-block lava wall stays unjumpable) —
				// only walk nodes may stand next to a hazard, at a penalty.
				if (HazardScanner.isWithinHazardBuffer(level, landing)) {
					continue;
				}
				double cost = 3.0 + (span - 1) * 0.4 + Math.abs(gain) * 0.5;
				result.add(new Edge(landing, cost, true));
				// Two-stage ascending chains come out of the natural
				// expansion: the +1 step-up landing is itself a node whose
				// jump edges continue across the gap onto a higher platform
				// (spec item 3) — the elevation-scoped floorless check
				// (item 4) keeps the depression under the gap from vetoing
				// that second jump.
			}
		}
		return result;
	}

	/**
	 * True when every cell strictly between {@code from} and the landing lacks
	 * a safe floor. Handles signed offsets: the interior is the rectangle
	 * spanned from (0,0) to (offsetX, offsetZ) in both directions, minus the
	 * two endpoints (takeoff block and landing block).
	 */
	private static boolean rectangleIsFloorless(Level level, BlockPos from, int offsetX, int offsetZ) {
		int startX = Math.min(0, offsetX);
		int endX = Math.max(0, offsetX);
		int startZ = Math.min(0, offsetZ);
		int endZ = Math.max(0, offsetZ);
		for (int sx = startX; sx <= endX; sx++) {
			for (int sz = startZ; sz <= endZ; sz++) {
				if ((sx == 0 && sz == 0) || (sx == offsetX && sz == offsetZ)) {
					continue;
				}
				Integer floor = findSafeFloor(level, from.offset(sx, 0, sz), from.getY());
				if (floor != null && floor >= from.getY() - 1) {
					// Elevation-scoped (spec item 4): only a floor at or above
					// from.getY() - 1 is a real ledge blocking the horizontal/
					// diagonal jump. Deeper floors are depressions and never
					// block gap jumps.
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * Highest safe floor in the column within {@code [feetY, feetY - 4]}
	 * (step-up +1 down to drop −3). Returns null for voids, fluids and columns
	 * whose first solid block is hazardous (lava, cactus, ...).
	 */
	private static Integer findSafeFloor(Level level, BlockPos column, int feetY) {
		for (int y = feetY; y >= feetY - 4; y--) {
			BlockPos pos = new BlockPos(column.getX(), y, column.getZ());
			BlockState state = level.getBlockState(pos);
			if (state.isAir() || state.getCollisionShape(level, pos).isEmpty()) {
				continue;
			}
			if (HazardScanner.isHazardBlock(state)) {
				return null;
			}
			return y;
		}
		return null;
	}

	/** Extra cost for standing inside the hazard clearance buffer (see the constant). */
	private static double hazardProximityCost(Level level, BlockPos node) {
		return HazardScanner.isWithinHazardBuffer(level, node) ? HAZARD_PROXIMITY_COST : 0.0;
	}

	private static boolean isWalkableNode(Level level, BlockPos node) {
		// Hazard blocks are solid walls for the planner — never a standing
		// spot. The 1.2-block buffer no longer vetoes the node itself: a
		// 1-block corridor floor sits 0.5 from the side lava and must stay
		// walkable (the proximity penalty keeps it a last resort instead).
		if (HazardScanner.isBufferedHazardBlock(level.getBlockState(node))) {
			return false;
		}
		BlockPos floor = node.below();
		BlockState floorState = level.getBlockState(floor);
		if (floorState.isAir() || floorState.getCollisionShape(level, floor).isEmpty()
				|| HazardScanner.isHazardBlock(floorState)) {
			return false;
		}
		return HazardScanner.isPassable(level, node) && HazardScanner.isPassable(level, node.above());
	}

	private static boolean inBounds(BlockPos node, BlockPos goal, int radius) {
		return chebyshev(node, goal) <= radius && Math.abs(node.getY() - goal.getY()) <= MAX_Y_SPAN;
	}

	private static int chebyshev(BlockPos a, BlockPos b) {
		return Math.max(Math.abs(a.getX() - b.getX()), Math.abs(a.getZ() - b.getZ()));
	}

	private static double heuristic(BlockPos a, BlockPos b) {
		return chebyshev(a, b);
	}
}
