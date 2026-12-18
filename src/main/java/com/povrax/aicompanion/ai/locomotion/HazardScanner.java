package com.povrax.aicompanion.ai.locomotion;

import com.povrax.aicompanion.ai.combat.CombatTactics;
import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Pure world-scanning helpers shared by locomotion and combat:
 *
 * <ul>
 *   <li>hazard classification (lava, fire, cactus, magma, campfires, ...),</li>
 *   <li>area hazard scoring used when picking retreat/escape vectors,</li>
 *   <li>gap detection in front of the companion (parkour jump candidates),</li>
 *   <li>narrow-bridge (1-block path over danger) detection,</li>
 *   <li>the safest escape direction away from a threat.</li>
 * </ul>
 *
 * <p>Every method is static and side-effect free so game tests can exercise
 * them directly against a built structure.
 */
public final class HazardScanner {
	/** Column classification: hazard directly in the way. */
	private static final int COLUMN_BLOCKED = Integer.MIN_VALUE;
	/** Column classification: no floor within the scan depth (void). */
	private static final int COLUMN_VOID = Integer.MAX_VALUE;
	/** Deepest floor a parkour jump may land on, relative to the current floor. */
	private static final int MAX_LANDING_DROP = 3;
	public static final int MAX_LANDING_RISE = 1;
	/** Maximum number of dangerous blocks (gap length) the companion may jump across. */
	private static final int MAX_GAP = 3;
	/** How far ahead, in blocks, gap detection looks. */
	private static final int GAP_SCAN_DEPTH = 6;
	/**
	 * Round-2 spec item 9: walkable run-up probes scanned before a gap is
	 * declared — the companion often stands a block or two behind the lip
	 * instead of on the exact outer pixel, and that stance used to make
	 * scanGap report "clear ground, nothing to jump".
	 */
	private static final int GAP_LEAD_PROBES = 2;
	/** Floor scan depth below the feet level (allows drops of up to {@link #MAX_LANDING_DROP}). */
	private static final int FLOOR_SCAN_DEPTH = 4;
	/** Horizontal buffer (blocks) kept around lava, fire, cactus and magma for all pathing. */
	public static final double HAZARD_CLEARANCE = 1.2;
	/**
	 * Active guardrail push threshold: the companion's centre must be within
	 * this many blocks of a hazard's face — i.e. actual block contact (the
	 * humanoid half-width is ~0.3) — before the locomotion layer shoves it
	 * away. Walking a block away from lava never pushes, so U-turn corners
	 * in one-block mazes cannot be shoved diagonally into the corner lava.
	 */
	public static final double GUARDRAIL_PUSH_DISTANCE = 0.35;
	/** Lateral nudge applied when centre-aligning inside a hazard corridor. */
	public static final double CORRIDOR_CENTERING_NUDGE = 0.08;
	/**
	 * Vanilla step height: rises at or below this are walked (or auto-stepped)
	 * by vanilla movement and must NEVER trigger a parkour hop — this is what
	 * keeps slab seams, dirt paths and gentle terrain slopes hop-free.
	 */
	public static final double STEP_HEIGHT = 0.6;

	private static final double[][] ESCAPE_DIRS = {
			{1.0, 0.0},
			{0.7071, 0.7071},
			{0.0, 1.0},
			{-0.7071, 0.7071},
			{-1.0, 0.0},
			{-0.7071, -0.7071},
			{0.0, -1.0},
			{0.7071, -0.7071},
	};

	private HazardScanner() {
	}

	// ------------------------------------------------------------------
	// Classification
	// ------------------------------------------------------------------

	/** True when the block hurts or blocks the companion (lava, fire, cactus, ...). */
	public static boolean isHazardBlock(BlockState state) {
		return state.is(Blocks.LAVA)
				|| state.is(Blocks.FIRE)
				|| state.is(Blocks.SOUL_FIRE)
				|| state.is(Blocks.MAGMA_BLOCK)
				|| state.is(Blocks.CAMPFIRE)
				|| state.is(Blocks.SOUL_CAMPFIRE)
				|| state.is(Blocks.CACTUS)
				|| state.is(Blocks.SWEET_BERRY_BUSH)
				|| state.is(Blocks.WITHER_ROSE)
				|| state.is(Blocks.POWDER_SNOW)
				|| state.is(Blocks.POINTED_DRIPSTONE)
				|| state.is(Blocks.COBWEB)
				|| state.getFluidState().is(FluidTags.LAVA);
	}

	/** True when the block at {@code pos} can be stood on (any collision, hazardous or not). */
	public static boolean hasFloor(Level level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		return !state.isAir() && !state.getCollisionShape(level, pos).isEmpty();
	}

	/** True when the block at {@code pos} is solid and safe to land on. */
	public static boolean isSafeFloor(Level level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		return !state.isAir() && !state.getCollisionShape(level, pos).isEmpty() && !isHazardBlock(state);
	}

	/**
	 * True when the block belongs to the hard-buffered hazard set: lava, fire,
	 * cactus, magma and powder snow (the companion must never wade into it and
	 * sink). These keep {@link #HAZARD_CLEARANCE} blocks of horizontal
	 * clearance from all pathing, jump trajectories and movement impulses.
	 */
	public static boolean isBufferedHazardBlock(BlockState state) {
		return state.is(Blocks.LAVA)
				|| state.is(Blocks.POWDER_SNOW)
				|| state.is(Blocks.FIRE)
				|| state.is(Blocks.SOUL_FIRE)
				|| state.is(Blocks.CACTUS)
				|| state.is(Blocks.MAGMA_BLOCK)
				|| state.getFluidState().is(FluidTags.LAVA);
	}

	/**
	 * True when the horizontal distance from the centre of {@code pos} to the
	 * nearest buffered-hazard block is below {@link #HAZARD_CLEARANCE}. The
	 * check spans two blocks horizontally and one up/down, i.e. the column the
	 * body occupies plus its floor.
	 */
	public static boolean isWithinHazardBuffer(Level level, BlockPos pos) {
		return isWithinHazardBuffer(level, pos, HAZARD_CLEARANCE);
	}

	/**
	 * Same check with a custom horizontal clearance (spec 4A item 4 uses
	 * 1.5 blocks for the anti-push guard).
	 */
	public static boolean isWithinHazardBuffer(Level level, BlockPos pos, double clearance) {
		double px = pos.getX() + 0.5;
		double pz = pos.getZ() + 0.5;
		for (int dx = -2; dx <= 2; dx++) {
			for (int dz = -2; dz <= 2; dz++) {
				for (int dy = -1; dy <= 1; dy++) {
					BlockPos hazardPos = pos.offset(dx, dy, dz);
					if (!isBufferedHazardBlock(level.getBlockState(hazardPos))) {
						continue;
					}
					double closestX = Math.max(hazardPos.getX(), Math.min(px, hazardPos.getX() + 1.0));
					double closestZ = Math.max(hazardPos.getZ(), Math.min(pz, hazardPos.getZ() + 1.0));
					if (Math.hypot(px - closestX, pz - closestZ) < clearance) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/**
	 * True when a lava/fire barrier sits between two points (spec 4A item
	 * 4): the straight horizontal line from {@code from} to {@code to} is
	 * sampled every 0.5 blocks at feet and head height for lava (source or
	 * flowing, via the lava fluid tag) or fire/soul-fire. Used with the
	 * path check to drop a target standing across an uncrossable barrier
	 * instead of staring at the lava edge.
	 */
	public static boolean isLavaBarrierBetween(Level level, Vec3 from, Vec3 to) {
		double dx = to.x - from.x;
		double dz = to.z - from.z;
		double distance = Math.hypot(dx, dz);
		if (distance < 1.0E-3) {
			return false;
		}
		double unitX = dx / distance;
		double unitZ = dz / distance;
		int y = (int) Math.floor(from.y);
		for (double step = 0.0; step <= distance + 1.0E-9; step += 0.5) {
			BlockPos feet = BlockPos.containing(from.x + unitX * step, y, from.z + unitZ * step);
			if (isLavaOrFire(level.getBlockState(feet)) || isLavaOrFire(level.getBlockState(feet.above()))) {
				return true;
			}
		}
		return false;
	}

	private static boolean isLavaOrFire(BlockState state) {
		return state.getFluidState().is(FluidTags.LAVA)
				|| state.is(Blocks.FIRE)
				|| state.is(Blocks.SOUL_FIRE);
	}

	/**
	 * Outward push (horizontal, magnitude ≤ 0.25) that shoves the companion back
	 * out of the contact range ({@link #GUARDRAIL_PUSH_DISTANCE}) of a hazard —
	 * the universal guardrail that keeps ANY goal (stroll, combat, scripted)
	 * from clipping into lava or cactus. Distances are measured from the
	 * companion's ACTUAL position ({@code px}, {@code pz}) to the hazard's
	 * face, so the push fires only on real block contact — never from a block
	 * away, which is what used to shove companions diagonally into the corner
	 * lava on U-turns. Returns {@link Vec3#ZERO} inside a corridor (the
	 * centreline nudge owns those) or when nothing is in contact range.
	 */
	public static Vec3 hazardRepulsion(Level level, BlockPos feet, double px, double pz) {
		if (isHazardCorridor(level, feet)) {
			// Inside a 1-block safe corridor the guardrail centre-aligns
			// instead of pushing: a contact push here would fight the
			// centreline nudge on every turn and steer the companion into
			// the corner lava.
			return Vec3.ZERO;
		}
		double pushX = 0.0;
		double pushZ = 0.0;
		for (int dx = -2; dx <= 2; dx++) {
			for (int dz = -2; dz <= 2; dz++) {
				for (int dy = -1; dy <= 1; dy++) {
					BlockPos hazardPos = feet.offset(dx, dy, dz);
					if (!isBufferedHazardBlock(level.getBlockState(hazardPos))) {
						continue;
					}
					// Signed gap from the actual position to the hazard's XZ
					// footprint (0 while the position overlaps the block).
					double gapX = px < hazardPos.getX() ? px - hazardPos.getX()
							: (px > hazardPos.getX() + 1.0 ? px - (hazardPos.getX() + 1.0) : 0.0);
					double gapZ = pz < hazardPos.getZ() ? pz - hazardPos.getZ()
							: (pz > hazardPos.getZ() + 1.0 ? pz - (hazardPos.getZ() + 1.0) : 0.0);
					boolean overlapping = gapX == 0.0 && gapZ == 0.0;
					// Chebyshev contact distance: a diagonally clipped corner
					// counts exactly like an orthogonal touch.
					double distance = Math.max(Math.abs(gapX), Math.abs(gapZ));
					if (!overlapping && distance >= GUARDRAIL_PUSH_DISTANCE) {
						continue;
					}
					double dirX;
					double dirZ;
					double strength;
					if (overlapping) {
						// Inside the hazard block: shove out through the nearest
						// face (away from its centre); dead-centre falls back
						// to the historical +X nudge.
						dirX = px - (hazardPos.getX() + 0.5);
						dirZ = pz - (hazardPos.getZ() + 0.5);
						double length = Math.sqrt(dirX * dirX + dirZ * dirZ);
						if (length < 1.0E-4) {
							dirX = 1.0;
							dirZ = 0.0;
						} else {
							dirX /= length;
							dirZ /= length;
						}
						strength = 1.0;
					} else {
						dirX = gapX / Math.max(distance, 1.0E-4);
						dirZ = gapZ / Math.max(distance, 1.0E-4);
						strength = (GUARDRAIL_PUSH_DISTANCE - distance) / GUARDRAIL_PUSH_DISTANCE;
					}
					pushX += dirX * strength;
					pushZ += dirZ * strength;
				}
			}
		}
		double magnitude = Math.hypot(pushX, pushZ);
		if (magnitude < 1.0E-4) {
			return Vec3.ZERO;
		}
		double scale = Math.min(0.25, magnitude) / magnitude;
		return new Vec3(pushX * scale, 0.0, pushZ * scale);
	}

	/**
	 * True when the companion stands in a one-block-wide safe corridor: hazard
	 * blocks directly on BOTH opposite sides (east/west or north/south) at
	 * body or floor level while the column itself stays safe. Inside such a
	 * corridor the guardrail must centre instead of push, otherwise the two
	 * opposing impulses cancel and stall the companion.
	 */
	public static boolean isHazardCorridor(Level level, BlockPos feet) {
		boolean west = sideHasHazard(level, feet, -1, 0);
		boolean east = sideHasHazard(level, feet, 1, 0);
		boolean north = sideHasHazard(level, feet, 0, -1);
		boolean south = sideHasHazard(level, feet, 0, 1);
		return (west && east) || (north && south);
	}

	private static boolean sideHasHazard(Level level, BlockPos feet, int dx, int dz) {
		return isBufferedHazardBlock(level.getBlockState(feet.offset(dx, 0, dz)))
				|| isBufferedHazardBlock(level.getBlockState(feet.below().offset(dx, 0, dz)));
	}

	/**
	 * Centre-aligning nudge for hazard corridors: pulls the companion toward
	 * the exact block centre ({@code x + 0.5, z + 0.5}) with a small bounded
	 * impulse. Returns {@link Vec3#ZERO} when not in a corridor — in that case
	 * the caller falls back to the contact-range {@link #hazardRepulsion}.
	 */
	public static Vec3 corridorCenterNudge(Level level, double entityX, double entityZ, BlockPos feet) {
		if (!isHazardCorridor(level, feet)) {
			return Vec3.ZERO;
		}
		double nudgeX = clamp(feet.getX() + 0.5 - entityX, -CORRIDOR_CENTERING_NUDGE, CORRIDOR_CENTERING_NUDGE);
		double nudgeZ = clamp(feet.getZ() + 0.5 - entityZ, -CORRIDOR_CENTERING_NUDGE, CORRIDOR_CENTERING_NUDGE);
		return new Vec3(nudgeX, 0.0, nudgeZ);
	}

	/**
	 * Keeps only the component of {@code nudge} perpendicular to the velocity
	 * vector: centreline alignment must never add (or remove) thrust along the
	 * direction of travel — on corridor turns a forward component is exactly
	 * what steers the companion into the corner. Nearly stationary callers
	 * (speed below 0.05) keep the full nudge so alignment can start motion.
	 */
	public static Vec3 perpToVelocity(Vec3 nudge, double velocityX, double velocityZ) {
		double speed = Math.sqrt(velocityX * velocityX + velocityZ * velocityZ);
		if (speed < 0.05) {
			return nudge;
		}
		double unitX = velocityX / speed;
		double unitZ = velocityZ / speed;
		double parallel = nudge.x * unitX + nudge.z * unitZ;
		return new Vec3(nudge.x - parallel * unitX, 0.0, nudge.z - parallel * unitZ);
	}

	private static double clamp(double value, double min, double max) {
		return Math.max(min, Math.min(max, value));
	}

	/** True when the block at {@code pos} is passable air/fluid and not hazardous. */
	public static boolean isPassable(Level level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		if (isHazardBlock(state)) {
			return false;
		}
		return state.isAir() || state.getCollisionShape(level, pos).isEmpty();
	}

	// ------------------------------------------------------------------
	// Scoring
	// ------------------------------------------------------------------

	/**
	 * Sums hazard blocks in a {@code (2r+1) x 3 x (2r+1)} box around {@code center}
	 * and adds a penalty for deep voids below. Used to compare retreat candidates.
	 */
	public static double scoreArea(Level level, BlockPos center, int radius) {
		double score = 0.0;
		for (int dx = -radius; dx <= radius; dx++) {
			for (int dz = -radius; dz <= radius; dz++) {
				for (int dy = -1; dy <= 1; dy++) {
					if (isHazardBlock(level.getBlockState(center.offset(dx, dy, dz)))) {
						score += 1.0;
					}
				}
				if (isVoidBelow(level, center.offset(dx, -1, dz), 3)) {
					score += 3.0;
				}
			}
		}
		return score;
	}

	/** True when no solid, non-hazardous floor exists within {@code depth} blocks below {@code top}. */
	public static boolean isVoidBelow(Level level, BlockPos top, int depth) {
		for (int i = 0; i <= depth; i++) {
			BlockPos pos = top.below(i);
			BlockState state = level.getBlockState(pos);
			if (!state.isAir() && !state.getCollisionShape(level, pos).isEmpty() && !isHazardBlock(state)) {
				return false;
			}
		}
		return true;
	}

	/** Deeper-than-this floor drop under an escape ray is a fall hazard (spec 3B item 5). */
	public static final int ESCAPE_MAX_DROP = 3;

	/**
	 * Escape-ray check (spec 3B item 5): marches in 0.5-block steps up to
	 * {@link CombatTactics#ESCAPE_RAY_LENGTH} blocks along {@code dir} and
	 * returns the clearance — the distance to the first buffered hazard
	 * block (lava, fire, cactus, ...) at feet or head height, or to the
	 * first column whose floor sits more than {@value #ESCAPE_MAX_DROP}
	 * blocks below the ray height (cliffs and voids). Returns the full ray
	 * length when the whole direction stays safe. Directions leading into
	 * lava/fire or off a >3-block drop must be strictly rejected by the
	 * combat breakout scoring.
	 */
	public static double escapeRayClearance(Level level, Vec3 from, Vec3 dir) {
		double horizontal = Math.hypot(dir.x, dir.z);
		if (horizontal < 1.0E-4) {
			return 0.0;
		}
		double unitX = dir.x / horizontal;
		double unitZ = dir.z / horizontal;
		int originY = (int) Math.floor(from.y);
		for (double step = 1.0; step <= CombatTactics.ESCAPE_RAY_LENGTH + 1.0E-9; step += 0.5) {
			int x = (int) Math.floor(from.x + unitX * step);
			int z = (int) Math.floor(from.z + unitZ * step);
			BlockPos feet = new BlockPos(x, originY, z);
			BlockState state = level.getBlockState(feet);
			BlockState head = level.getBlockState(feet.above());
			if (isBufferedHazardBlock(state) || isBufferedHazardBlock(head)) {
				return step - 0.5;
			}
			if (!hasEscapeFloor(level, feet, originY)) {
				return step - 0.5;
			}
		}
		return CombatTactics.ESCAPE_RAY_LENGTH;
	}

	/** True when a floor exists within {@link #ESCAPE_MAX_DROP} below the ray height. */
	private static boolean hasEscapeFloor(Level level, BlockPos feet, int originY) {
		for (int y = feet.getY(); y >= originY - ESCAPE_MAX_DROP; y--) {
			BlockPos pos = new BlockPos(feet.getX(), y, feet.getZ());
			BlockState state = level.getBlockState(pos);
			if (!state.isAir() && !state.getCollisionShape(level, pos).isEmpty()) {
				return originY - y <= ESCAPE_MAX_DROP;
			}
		}
		return false;
	}

	/**
	 * Picks the direction (unit XZ vector out of 8 compass points) with the lowest
	 * hazard score around a candidate two-and-a-half blocks away from
	 * {@code origin}, preferring directions that lead away from {@code awayFrom}.
	 */

	public static Vec3 safestEscapeDir(Level level, BlockPos origin, Vec3 awayFrom) {
		double ax = awayFrom.x;
		double az = awayFrom.z;
		double length = Math.sqrt(ax * ax + az * az);
		if (length < 1.0E-4) {
			ax = 1.0;
			az = 0.0;
		} else {
			ax /= length;
			az /= length;
		}

		double bestScore = Double.MAX_VALUE;
		double bestToward = Double.NEGATIVE_INFINITY;
		double bestDx = ax;
		double bestDz = az;
		for (double[] dir : ESCAPE_DIRS) {
			BlockPos candidate = origin.offset((int) Math.round(dir[0] * 2.5), 0, (int) Math.round(dir[1] * 2.5));
			double score = scoreArea(level, candidate, 1);
			double toward = dir[0] * ax + dir[1] * az;
			if (toward < 0.0) {
				// Points back at the threat: heavily discourage unless it is the only safe way.
				score += -toward * 4.0;
			}
			// Equal scores (e.g. all candidates off the platform edge) break
			// toward the direction that actually points away from the threat —
			// otherwise the fixed list order can pick a sideways/diagonal
			// escape and the retreat winds instead of gaining distance.
			if (score < bestScore || (score == bestScore && toward > bestToward)) {
				bestToward = toward;
				bestScore = score;
				bestDx = dir[0];
				bestDz = dir[1];
			}
		}
		return new Vec3(bestDx, 0.0, bestDz);
	}

	/**
	 * True when {@code feet} stands in a confined cave tunnel along
	 * {@code retreatDir} (combat spec item 10): solid, impassable walls
	 * within 1.5 blocks on BOTH perpendicular sides. Ring/flee movement in
	 * such a tunnel must retreat straight back along the axis — angled
	 * candidates slam into the walls.
	 */
	public static boolean isConfinedTunnel(Level level, BlockPos feet, Vec3 retreatDir) {
		double dx = retreatDir.x;
		double dz = retreatDir.z;
		double length = Math.sqrt(dx * dx + dz * dz);
		if (length < 1.0E-4) {
			return false;
		}
		dx /= length;
		dz /= length;
		// Perpendicular unit vector on the XZ plane.
		double px = -dz;
		double pz = dx;
		boolean sideA = false;
		boolean sideB = false;
		for (double distance = 0.5; distance <= 1.5 + 1.0E-9; distance += 0.5) {
			BlockPos a = BlockPos.containing(feet.getX() + 0.5 + px * distance,
					feet.getY() + 0.5, feet.getZ() + 0.5 + pz * distance);
			BlockPos b = BlockPos.containing(feet.getX() + 0.5 - px * distance,
					feet.getY() + 0.5, feet.getZ() + 0.5 - pz * distance);
			if (!isPassable(level, a)) {
				sideA = true;
			}
			if (!isPassable(level, b)) {
				sideB = true;
			}
		}
		return sideA && sideB;
	}

	/** Up to twelve "block @ x,y,z" strings describing hazards around the companion. */
	public static List<String> describeSurroundings(Level level, BlockPos center) {
		List<String> found = new ArrayList<>();
		for (int dx = -2; dx <= 2 && found.size() < 12; dx++) {
			for (int dz = -2; dz <= 2 && found.size() < 12; dz++) {
				for (int dy = -1; dy <= 1 && found.size() < 12; dy++) {
					BlockPos pos = center.offset(dx, dy, dz);
					BlockState state = level.getBlockState(pos);
					if (isHazardBlock(state)) {
						found.add(BuiltInRegistries.BLOCK.getKey(state.getBlock())
								+ " @ " + pos.getX() + "," + pos.getY() + "," + pos.getZ());
					}
				}
			}
		}
		return found;
	}

	// ------------------------------------------------------------------
	// Parkour: gap / hazard crossing
	// ------------------------------------------------------------------

	/** Result of a gap scan: a jump to perform, or {@link #NONE}. */
	public record GapResult(boolean jump, BlockPos landing, int gapLength) {
		public static final GapResult NONE = new GapResult(false, BlockPos.ZERO, 0);

		/**
		 * A +1 step-up hop carries no gap columns: it must be logged and
		 * physics-treated as a hop (no landing brake), never as a "gap jump".
		 */
		public boolean isStepUp() {
			return this.jump && this.gapLength == 0;
		}

		@Override
		public String toString() {
			return "GapResult[jump=" + this.jump + ", landing=" + this.landing + ", gap=" + this.gapLength + "]";
		}
	}

	/**
	 * Scans up to {@value #GAP_SCAN_DEPTH} blocks ahead along {@code heading} for a
	 * gap or hazardous floor (lava, cactus, ...) short enough to jump across with a
	 * safe landing on the other side.
	 *
	 * @param feet the block the companion's feet occupy (air level above the floor)
	 * @param heading horizontal travel direction (need not be normalized)
	 */
	public static GapResult scanGap(Level level, BlockPos feet, Vec3 heading) {
		double hx = heading.x;
		double hz = heading.z;
		double horizontal = Math.sqrt(hx * hx + hz * hz);
		if (horizontal < 1.0E-4) {
			return GapResult.NONE;
		}
		hx /= horizontal;
		hz /= horizontal;

		// Actual walking surface under the companion. Comparing block Ys is
		// wrong for floors whose top is below a full block (dirt paths 0.9375,
		// slabs 0.5, snow layers): the feet block itself is solid there, and a
		// naive Y comparison misreads every flat seam as a +1 step-up.
		Double currentTop = floorTop(level, feet, feet.getY());
		if (currentTop == null) {
			return GapResult.NONE;
		}

		// Advance probes Chebyshev-wise so diagonal headings step one block at
		// a time instead of rounding two identical (1,1) probes (or skipping).
		double scale = 1.0 / Math.max(Math.abs(hx), Math.abs(hz));
		double sx = hx * scale;
		double sz = hz * scale;

		int gap = 0;
		int lead = 0;
		for (int i = 1; i <= GAP_SCAN_DEPTH; i++) {
			BlockPos probe = feet.offset((int) Math.round(sx * i), 0, (int) Math.round(sz * i));
			if (columnHasWater(level, probe, feet.getY())) {
				if (gap == 0) {
					// Water right ahead: just walk (or swim) in, no jump needed.
					return GapResult.NONE;
				}
				if (gap <= MAX_GAP) {
					// Landing in water: the fall is forgiven (drops into water are safe).
					BlockPos waterLanding = probe;
					boolean clearance = isPassable(level, waterLanding.above())
							&& isPassable(level, waterLanding.above().above())
							&& !isWithinHazardBuffer(level, waterLanding);
					if (clearance) {
						return new GapResult(true, waterLanding, gap);
					}
				}
				return GapResult.NONE;
			}
			int floorY = classifyColumn(level, probe, feet.getY());
			if (floorY == COLUMN_BLOCKED || floorY == COLUMN_VOID) {
				gap++;
				continue;
			}
			double landingTop = floorTopAt(level, new BlockPos(probe.getX(), floorY, probe.getZ()));
			if (gap == 0) {
				if (i == 1) {
					double rise = landingTop - currentTop;
					// Hop ONLY when the rise exceeds the vanilla step height:
					// flat ground, slab seams (+0.5), dirt paths (+0.0625)
					// and gentle slopes are walked, never hopped.
					if (rise > STEP_HEIGHT + 1.0E-6 && rise <= MAX_LANDING_RISE + 1.0E-6) {
						// Step-up: an adjacent ledge exactly one block higher —
						// hop onto it instead of walking around the obstacle.
						BlockPos landing = new BlockPos(probe.getX(), floorY, probe.getZ());
						boolean clearance = isPassable(level, landing.above())
								&& isPassable(level, landing.above().above())
								&& !isWithinHazardBuffer(level, probe);
						if (clearance) {
							return new GapResult(true, landing, 0);
						}
					}
				}
				// Round-2 spec item 9: clear ground straight ahead — but a
				// companion standing up to ~1.5 blocks behind the lip still
				// gets its jump. Keep probing through a short walkable
				// run-up before declaring "nothing to jump"; the landing
				// speed is scaled from the true feet->landing distance, so
				// the extra runway is already accounted for downstream.
				lead++;
				if (lead > GAP_LEAD_PROBES) {
					return GapResult.NONE;
				}
				continue;
			}
			double heightDiff = landingTop - currentTop;
			boolean suitable = gap <= MAX_GAP
					&& heightDiff >= -MAX_LANDING_DROP - 1.0E-6
					&& heightDiff <= MAX_LANDING_RISE + 1.0E-6;
			if (suitable) {
				BlockPos landing = new BlockPos(probe.getX(), floorY, probe.getZ());
				boolean clearance = isPassable(level, landing.above())
						&& isPassable(level, landing.above().above())
						&& !isWithinHazardBuffer(level, probe);
				if (clearance) {
					return new GapResult(true, landing, gap);
				}
			}
			return GapResult.NONE;
		}
		return GapResult.NONE;
	}

	/**
	 * Top surface (world Y) of the floor the column rests on, scanning from
	 * {@code startY} down FLOOR_SCAN_DEPTH blocks. Returns null when
	 * no floor exists. The feet block itself is included: on floors with a
	 * sub-full top (paths, slabs, snow) the companion's feet block IS solid.
	 */
	public static Double floorTop(Level level, BlockPos column, int startY) {
		for (int y = startY; y >= startY - FLOOR_SCAN_DEPTH; y--) {
			BlockPos pos = new BlockPos(column.getX(), y, column.getZ());
			BlockState state = level.getBlockState(pos);
			if (state.isAir()) {
				continue;
			}
			var shape = state.getCollisionShape(level, pos);
			if (!shape.isEmpty()) {
				return y + shape.max(Direction.Axis.Y);
			}
		}
		return null;
	}

	/** Top surface (world Y) of the (already located) floor block at {@code floorPos}. */
	public static double floorTopAt(Level level, BlockPos floorPos) {
		BlockState state = level.getBlockState(floorPos);
		return floorPos.getY() + state.getCollisionShape(level, floorPos).max(Direction.Axis.Y);
	}

	/** True when the column contains water anywhere between {@code feetY} and {@code feetY -4}. */
	private static boolean columnHasWater(Level level, BlockPos column, int feetY) {
		for (int y = feetY; y >= feetY - FLOOR_SCAN_DEPTH; y--) {
			BlockPos pos = new BlockPos(column.getX(), y, column.getZ());
			if (level.getFluidState(pos).is(FluidTags.WATER)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Classifies the column at feet level: returns the floor Y (safe landing),
	 * {@link #COLUMN_BLOCKED} when a hazard sits at body height or on the floor,
	 * or {@link #COLUMN_VOID} when no floor exists within
	 * FLOOR_SCAN_DEPTH blocks down (drops of up to
	 * {@link #MAX_LANDING_DROP} are acceptable landings).
	 */
	private static int classifyColumn(Level level, BlockPos column, int feetY) {
		if (isHazardBlock(level.getBlockState(column)) || isHazardBlock(level.getBlockState(column.above()))) {
			return COLUMN_BLOCKED;
		}
		for (int y = feetY; y >= feetY - FLOOR_SCAN_DEPTH; y--) {
			BlockPos pos = new BlockPos(column.getX(), y, column.getZ());
			BlockState state = level.getBlockState(pos);
			if (state.isAir()) {
				continue;
			}
			if (!state.getCollisionShape(level, pos).isEmpty()) {
				return isHazardBlock(state) ? COLUMN_BLOCKED : y;
			}
		}
		return COLUMN_VOID;
	}

	// ------------------------------------------------------------------
	// Parkour: narrow bridge
	// ------------------------------------------------------------------

	/**
	 * True when both sides of the companion's heading are open air with a deep
	 * drop (or hazard) beside the path — i.e. a one-block-wide bridge where the
	 * companion should slow down and hug the block centre.
	 */
	public static boolean isNarrowPath(Level level, BlockPos feet, Vec3 heading) {
		double hx = heading.x;
		double hz = heading.z;
		double horizontal = Math.sqrt(hx * hx + hz * hz);
		if (horizontal < 1.0E-4) {
			return false;
		}
		hx /= horizontal;
		hz /= horizontal;

		int ox = (int) Math.round(-hz);
		int oz = (int) Math.round(hx);
		if (ox == 0 && oz == 0) {
			return false;
		}
		BlockPos sideA = feet.offset(ox, 0, oz);
		BlockPos sideB = feet.offset(-ox, 0, -oz);
		return isSideDropOrHazard(level, sideA) && isSideDropOrHazard(level, sideB);
	}

	private static boolean isSideDropOrHazard(Level level, BlockPos side) {
		boolean hazardBeside = isHazardBlock(level.getBlockState(side))
				|| isHazardBlock(level.getBlockState(side.below()));
		if (hazardBeside) {
			return true;
		}
		if (!isPassable(level, side)) {
			// Solid wall beside: a corridor, not a bridge.
			return false;
		}
		// A drop of two or more blocks beside the path makes it a bridge.
		return isVoidBelow(level, side.below(), 2);
	}
}
