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

import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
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
	/**
	 * Phase 5 TPS guard (spec 5A item 1): wall-clock budget for one
	 * {@code plan()} call. The spec suggested 2ms, but measured plans need
	 * up to ~70 expansions (a cliff course) at ~50us each plus a cold first
	 * call (~4ms observed); 15ms bounds every measured plan while keeping
	 * the worst-case hitch well under a tick.
	 */
	public static final long PLAN_BUDGET_NANOS = 15_000_000L;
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
		Scratch scratch = new Scratch();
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
			for (Edge edge : edges(level, current.pos, goalFeet, radius, scratch)) {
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
		if (goalFrame == null) {
			return null;
		}
		return reconstruct(goalFrame);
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

	/**
	 * Per-plan caches: one {@code plan()} call explores a single world
	 * snapshot, so floor scans, walkability flags and hazard-buffer cells
	 * are computed once per unique position. The union hazard scan in
	 * {@link #edges} is what keeps a plan inside
	 * {@link #PLAN_BUDGET_NANOS} — per-candidate 5x5x3 buffer scans used
	 * to dominate the wall-clock budget (~70% of every expansion).
	 */
	private static final class Scratch {
		/** column + scan-start Y -> floorY, or -1 for void/hazard columns. */
		final Long2IntOpenHashMap floors = new Long2IntOpenHashMap();
		/** position -> floor top (y + shape height). */
		final Long2DoubleOpenHashMap tops = new Long2DoubleOpenHashMap();
		/** standing node -> walkable flag. */
		final Long2BooleanOpenHashMap walkable = new Long2BooleanOpenHashMap();
		/** cell -> isBufferedHazardBlock, filled lazily across expansions. */
		final Long2BooleanOpenHashMap hazardCell = new Long2BooleanOpenHashMap();
	}

	private static List<Edge> edges(Level level, BlockPos from, BlockPos goal, int radius, Scratch scratch) {
		List<Edge> result = new ArrayList<>(64);
		Double fromTop = cachedFloorTop(level, from, scratch);
		if (fromTop == null) {
			return result;
		}

		// Pass 1 — walk edges (8 neighbours, flat or down only; step-ups
		// become jump edges below) and jump landings (up to MAX_JUMP_OFFSET
		// away, gains capped at +1). Hazard-buffer tests are deferred to
		// the union scan in pass 2.
		List<BlockPos> walkNodes = new ArrayList<>(8);
		List<Double> walkBase = new ArrayList<>(8);
		List<BlockPos> landings = new ArrayList<>(16);
		List<Double> jumpCosts = new ArrayList<>(16);
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				if (dx == 0 && dz == 0) {
					continue;
				}
				BlockPos column = from.offset(dx, 0, dz);
				Integer floorY = cachedSafeFloor(level, column, from.getY(), scratch);
				if (floorY == null) {
					continue;
				}
				BlockPos node = new BlockPos(column.getX(), floorY + 1, column.getZ());
				double nodeTop = cachedFloorTopAt(level, new BlockPos(column.getX(), floorY, column.getZ()), scratch);
				if (nodeTop - fromTop > HazardScanner.STEP_HEIGHT + 1.0E-6) {
					continue;
				}
				if (!inBounds(node, goal, radius) || !cachedWalkable(level, node, scratch)) {
					continue;
				}
				walkNodes.add(node);
				walkBase.add(1.0 + Math.abs(nodeTop - fromTop) * 0.5);
			}
		}
		for (int offsetX = -MAX_JUMP_OFFSET; offsetX <= MAX_JUMP_OFFSET; offsetX++) {
			for (int offsetZ = -MAX_JUMP_OFFSET; offsetZ <= MAX_JUMP_OFFSET; offsetZ++) {
				if (offsetX == 0 && offsetZ == 0) {
					continue;
				}
				int span = Math.max(Math.abs(offsetX), Math.abs(offsetZ));
				BlockPos column = from.offset(offsetX, 0, offsetZ);
				Integer floorY = cachedSafeFloor(level, column, from.getY(), scratch);
				if (floorY == null) {
					continue;
				}
				BlockPos landing = new BlockPos(column.getX(), floorY + 1, column.getZ());
				double landingTop = cachedFloorTopAt(level, new BlockPos(column.getX(), floorY, column.getZ()), scratch);
				double gain = landingTop - fromTop;
				if (gain > HazardScanner.MAX_LANDING_RISE + 1.0E-6) {
					continue;
				}
				if (span == 1 && Math.abs(gain - HazardScanner.MAX_LANDING_RISE) > 1.0E-6) {
					// Adjacent columns that are flat or lower are walk edges.
					continue;
				}
				// Cheap bounds/walkability first; the floorless-rectangle
				// scan only runs for landings that matter. Reordering the
				// conjunction keeps the exact same edge set.
				if (!inBounds(landing, goal, radius) || !cachedWalkable(level, landing, scratch)) {
					continue;
				}
				// Only real jumps need a floorless rectangle: an adjacent
				// (span 1) +1 step-up hops in place — diagonal neighbours
				// around a roof or spiral staircase normally have floors in
				// the corner cells, which must not veto the edge.
				if (span >= 2 && !rectangleIsFloorless(level, from, offsetX, offsetZ, scratch)) {
					continue;
				}
				landings.add(landing);
				jumpCosts.add(3.0 + (span - 1) * 0.4 + Math.abs(gain) * 0.5);
			}
		}

		// Pass 2 — scan the bounding rectangle of every candidate spot's
		// 5x5x3 buffer box exactly once (cell-level cache across the plan),
		// then run the exact clearance test only against cells that really
		// are buffered hazards. The rectangle may contain cells outside any
		// single box, but the distance test ignores those, so semantics are
		// identical to HazardScanner.isWithinHazardBuffer — and a plain
		// rectangular scan needs no per-cell dedup bookkeeping.
		List<long[]> hazards = new ArrayList<>();
		if (!walkNodes.isEmpty() || !landings.isEmpty()) {
			int minX = Integer.MAX_VALUE;
			int maxX = Integer.MIN_VALUE;
			int minY = Integer.MAX_VALUE;
			int maxY = Integer.MIN_VALUE;
			int minZ = Integer.MAX_VALUE;
			int maxZ = Integer.MIN_VALUE;
			for (int i = 0; i < walkNodes.size(); i++) {
				BlockPos spot = walkNodes.get(i);
				minX = Math.min(minX, spot.getX() - 2);
				maxX = Math.max(maxX, spot.getX() + 2);
				minY = Math.min(minY, spot.getY() - 1);
				maxY = Math.max(maxY, spot.getY() + 1);
				minZ = Math.min(minZ, spot.getZ() - 2);
				maxZ = Math.max(maxZ, spot.getZ() + 2);
			}
			for (BlockPos landing : landings) {
				minX = Math.min(minX, landing.getX() - 2);
				maxX = Math.max(maxX, landing.getX() + 2);
				minY = Math.min(minY, landing.getY() - 1);
				maxY = Math.max(maxY, landing.getY() + 1);
				minZ = Math.min(minZ, landing.getZ() - 2);
				maxZ = Math.max(maxZ, landing.getZ() + 2);
			}
			for (int x = minX; x <= maxX; x++) {
				for (int z = minZ; z <= maxZ; z++) {
					for (int y = minY; y <= maxY; y++) {
						long key = new BlockPos(x, y, z).asLong();
						if (!scratch.hazardCell.containsKey(key)) {
							scratch.hazardCell.put(key, HazardScanner.isBufferedHazardBlock(
									level.getBlockState(new BlockPos(x, y, z))));
						}
						if (scratch.hazardCell.get(key)) {
							hazards.add(new long[] {x, z});
						}
					}
				}
			}
		}
		for (int i = 0; i < walkNodes.size(); i++) {
			BlockPos node = walkNodes.get(i);
			double cost = walkBase.get(i)
					+ (withinBuffer(node, hazards) ? HAZARD_PROXIMITY_COST : 0.0);
			result.add(new Edge(node, cost, false));
		}
		for (int i = 0; i < landings.size(); i++) {
			BlockPos landing = landings.get(i);
			// Safe-landing contract: jumps never LAND inside the hazard
			// clearance buffer (a 3-block lava wall stays unjumpable) —
			// only walk nodes may stand next to a hazard, at a penalty.
			if (withinBuffer(landing, hazards)) {
				continue;
			}
			result.add(new Edge(landing, jumpCosts.get(i), true));
		}
		return result;
	}

	/**
	 * Exact port of the horizontal clearance test in
	 * {@link HazardScanner#isWithinHazardBuffer(Level, BlockPos)} against a
	 * pre-scanned hazard-cell list.
	 */
	private static boolean withinBuffer(BlockPos spot, List<long[]> hazards) {
		if (hazards.isEmpty()) {
			return false;
		}
		double px = spot.getX() + 0.5;
		double pz = spot.getZ() + 0.5;
		for (long[] hazard : hazards) {
			double closestX = Math.max(hazard[0], Math.min(px, hazard[0] + 1.0));
			double closestZ = Math.max(hazard[1], Math.min(pz, hazard[1] + 1.0));
			if (Math.hypot(px - closestX, pz - closestZ) < HazardScanner.HAZARD_CLEARANCE) {
				return true;
			}
		}
		return false;
	}

	private static Double cachedFloorTop(Level level, BlockPos from, Scratch scratch) {
		long key = from.asLong();
		if (!scratch.tops.containsKey(key)) {
			Double top = HazardScanner.floorTop(level, from, from.getY());
			scratch.tops.put(key, top == null ? Double.NaN : top);
		}
		double cached = scratch.tops.get(key);
		return Double.isNaN(cached) ? null : cached;
	}

	private static double cachedFloorTopAt(Level level, BlockPos floorPos, Scratch scratch) {
		long key = floorPos.asLong();
		if (!scratch.tops.containsKey(key)) {
			scratch.tops.put(key, HazardScanner.floorTopAt(level, floorPos));
		}
		return scratch.tops.get(key);
	}

	private static Integer cachedSafeFloor(Level level, BlockPos column, int feetY, Scratch scratch) {
		long key = new BlockPos(column.getX(), feetY, column.getZ()).asLong();
		if (!scratch.floors.containsKey(key)) {
			Integer floor = findSafeFloor(level, column, feetY);
			scratch.floors.put(key, floor == null ? -1 : floor);
		}
		int cached = scratch.floors.get(key);
		return cached == -1 ? null : cached;
	}

	private static boolean cachedWalkable(Level level, BlockPos node, Scratch scratch) {
		long key = node.asLong();
		if (!scratch.walkable.containsKey(key)) {
			scratch.walkable.put(key, isWalkableNode(level, node));
		}
		return scratch.walkable.get(key);
	}

	/**
	 * True when every cell strictly between {@code from} and the landing lacks
	 * a safe floor. Handles signed offsets: the interior is the rectangle
	 * spanned from (0,0) to (offsetX, offsetZ) in both directions, minus
	 * the two endpoints (takeoff block and landing block).
	 *
	 * <p>Phase 6 polish (spec 1.21.4 item 10a): a DIAGONAL jump is judged
	 * only on the cells its actual trajectory crosses (t = 0.25 / 0.5 /
	 * 0.75), never on the whole AABB rectangle — an off-axis corner block
	 * must not veto a valid diagonal air-island hop.
	 */
	private static boolean rectangleIsFloorless(Level level, BlockPos from, int offsetX, int offsetZ,
			Scratch scratch) {
		if (offsetX != 0 && offsetZ != 0) {
			for (BlockPos cell : diagonalTrajectoryCells(from, offsetX, offsetZ)) {
				if (floorBlocksJump(level, from,
						cell.getX() - from.getX(), cell.getZ() - from.getZ(), scratch)) {
					return false;
				}
			}
			return true;
		}
		int startX = Math.min(0, offsetX);
		int endX = Math.max(0, offsetX);
		int startZ = Math.min(0, offsetZ);
		int endZ = Math.max(0, offsetZ);
		for (int sx = startX; sx <= endX; sx++) {
			for (int sz = startZ; sz <= endZ; sz++) {
				if ((sx == 0 && sz == 0) || (sx == offsetX && sz == offsetZ)) {
					continue;
				}
				if (floorBlocksJump(level, from, sx, sz, scratch)) {
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * Phase 6 polish (spec 1.21.4 item 10a): the interior cells a DIAGONAL
	 * jump actually flies through, sampled at t = 0.25 / 0.5 / 0.75 of the
	 * takeoff->landing line. Deliberately NOT the whole AABB rectangle — an
	 * off-axis corner block must not veto a valid diagonal air-island hop.
	 * The takeoff and landing cells themselves are excluded.
	 */
	public static List<BlockPos> diagonalTrajectoryCells(BlockPos from, int offsetX, int offsetZ) {
		List<BlockPos> cells = new ArrayList<>();
		if (offsetX == 0 || offsetZ == 0) {
			return cells;
		}
		double[] trajectory = {0.25D, 0.5D, 0.75D};
		for (double t : trajectory) {
			int sx = (int) Math.round(offsetX * t);
			int sz = (int) Math.round(offsetZ * t);
			if ((sx == 0 && sz == 0) || (sx == offsetX && sz == offsetZ)) {
				continue;
			}
			BlockPos cell = from.offset(sx, 0, sz);
			if (!cells.contains(cell)) {
				cells.add(cell);
			}
		}
		return cells;
	}

	/**
	 * True when the column {@code (sx, sz)} relative to {@code from} holds a
	 * ledge at or above {@code from.getY() - 1} — a real blocker for a
	 * horizontal / diagonal gap jump. Deeper floors are depressions and
	 * never block (spec item 4).
	 */
	private static boolean floorBlocksJump(Level level, BlockPos from, int sx, int sz, Scratch scratch) {
		Integer floor = cachedSafeFloor(level, from.offset(sx, 0, sz), from.getY(), scratch);
		return floor != null && floor >= from.getY() - 1;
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
