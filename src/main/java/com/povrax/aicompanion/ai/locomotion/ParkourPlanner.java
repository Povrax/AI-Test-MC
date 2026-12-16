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
 * <p>Every node must keep the {@link HazardScanner#HAZARD_CLEARANCE} horizontal
 * buffer away from lava, fire, cactus and magma, and every landing must have two
 * blocks of clearance above it.
 */
public final class ParkourPlanner {
	/** Planning radius around the goal, in blocks. */
	public static final int RADIUS = 24;
	/** Hard cap on A* expansions so a plan never stalls a tick. */
	private static final int MAX_EXPANSIONS = 30000;
	/** Vertical span (relative to the goal) the search may wander through. */
	private static final int MAX_Y_SPAN = 8;
	/** A jump edge spans this many blocks of horizontal gap (1–3) plus the landing. */
	private static final int MAX_JUMP_OFFSET = 4;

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
		while (!open.isEmpty() && expansions < MAX_EXPANSIONS) {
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

	private static List<Edge> edges(Level level, BlockPos from, BlockPos goal, int radius) {
		List<Edge> result = new ArrayList<>(24);

		// Walk edges: 8 neighbours, step up at most +1, drop at most 3.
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
				if (!inBounds(node, goal, radius) || !isWalkableNode(level, node)) {
					continue;
				}
				double cost = 1.0 + Math.abs(node.getY() - from.getY()) * 0.5;
				result.add(new Edge(node, cost, false));
			}
		}

		// Jump edges: landings2–4 blocks away (1–3 block gaps), gain ≤ +1.
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				if (dx == 0 && dz == 0) {
					continue;
				}
				for (int offset = 2; offset <= MAX_JUMP_OFFSET; offset++) {
					boolean gap = true;
					for (int step = 1; step < offset && gap; step++) {
						BlockPos mid = from.offset(dx * step, 0, dz * step);
						if (findSafeFloor(level, mid, from.getY()) != null) {
							// Walkable column in between: walking chains reach it instead.
							gap = false;
						}
					}
					if (!gap) {
						break;
					}
					BlockPos column = from.offset(dx * offset, 0, dz * offset);
					Integer floorY = findSafeFloor(level, column, from.getY());
					if (floorY == null) {
						continue;
					}
					BlockPos landing = new BlockPos(column.getX(), floorY + 1, column.getZ());
					if (landing.getY() - from.getY() > 1) {
						continue;
					}
					if (!inBounds(landing, goal, radius) || !isWalkableNode(level, landing)) {
						continue;
					}
					double cost = 3.0 + (offset - 1) * 0.4 + Math.abs(landing.getY() - from.getY()) * 0.5;
					result.add(new Edge(landing, cost, true));
					break; // Nearest valid landing per direction.
				}
			}
		}
		return result;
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
		if (HazardScanner.isWithinHazardBuffer(level, node)) {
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
