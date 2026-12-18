package com.povrax.aicompanion.ai.debug;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import com.povrax.aicompanion.ai.locomotion.HazardScanner;
import com.povrax.aicompanion.entity.CompanionEntity;

/**
 * Per-companion telemetry: a ring buffer of the last {@link #HISTORY_LIMIT}
 * decision entries (goal changes, parkour jumps, dodges, retreats, errors)
 * plus the live state sample (active goal, speed mode, hazard score, target)
 * that the F8 debug HUD and {@code /companion debug dump} are built from.
 *
 * <p>All access happens on the server thread.
 */
public final class CompanionDebugTracker {
	/** Maximum number of decision entries kept for the dump. */
	public static final int HISTORY_LIMIT = 50;
	/** Identical entries within this many ticks are collapsed into one. */
	private static final int DEDUPE_WINDOW = 20;

	/** One recorded decision/event. */
	public record Entry(int tick, String type, String message) {
	}

	private final ArrayDeque<Entry> history = new ArrayDeque<>();

	private String activeGoal = "idle";
	private String pendingPhase = "";
	private boolean phaseDirty = false;
	private String speedMode = "idle";
	private double targetX = Double.NaN;
	private double targetY = Double.NaN;
	private double targetZ = Double.NaN;
	private float hazardScore = 0.0F;
	private String lastError = "";
	private int errorCount = 0;
	private String lastType = "";
	private String lastMessage = "";
	private int lastTick = Integer.MIN_VALUE / 2;

	// ------------------------------------------------------------------
	// State written by goals during the tick
	// ------------------------------------------------------------------

	/** Goals stamp their phase (e.g. {@code follow/sprint}, {@code combat/kite}) every tick they run. */
	public void setPhase(String phase, double x, double y, double z) {
		this.pendingPhase = phase;
		this.phaseDirty = true;
		this.targetX = x;
		this.targetY = y;
		this.targetZ = z;
	}

	public void setSpeedMode(String mode) {
		this.speedMode = mode;
	}

	public void setHazardScore(float score) {
		this.hazardScore = score;
	}

	/** Freezes this tick's goal name; called at the end of the companion's server tick. */
	public void finalizeTick(CompanionEntity companion) {
		if (this.phaseDirty) {
			this.activeGoal = this.pendingPhase;
			this.phaseDirty = false;
		} else {
			this.activeGoal = companion.runningGoalSummary();
			this.targetX = Double.NaN;
			this.targetY = Double.NaN;
			this.targetZ = Double.NaN;
			this.speedMode = "idle";
		}
	}

	// ------------------------------------------------------------------
	// Decision log
	// ------------------------------------------------------------------

	public void record(int tick, String type, String message) {
		if (type.equals(this.lastType) && message.equals(this.lastMessage) && tick - this.lastTick < DEDUPE_WINDOW) {
			return;
		}
		this.history.addLast(new Entry(tick, type, message));
		while (this.history.size() > HISTORY_LIMIT) {
			this.history.removeFirst();
		}
		this.lastType = type;
		this.lastMessage = message;
		this.lastTick = tick;
	}

	public void recordError(int tick, Throwable error) {
		this.errorCount++;
		this.lastError = error.getClass().getSimpleName() + ": " + String.valueOf(error.getMessage());
		this.record(tick, "error", this.lastError);
	}

	public List<Entry> tail(int n) {
		List<Entry> out = new ArrayList<>(Math.min(n, this.history.size()));
		int skip = Math.max(0, this.history.size() - n);
		int index = 0;
		for (Entry entry : this.history) {
			if (index++ >= skip) {
				out.add(entry);
			}
		}
		return out;
	}

	/** The last {@code n} entries as plain lines, suitable for the HUD overlay. */
	public String tailText(int n) {
		StringBuilder builder = new StringBuilder();
		for (Entry entry : tail(n)) {
			if (builder.length() > 0) {
				builder.append('\n');
			}
			builder.append('t').append(entry.tick())
					.append(" [").append(entry.type()).append("] ")
					.append(entry.message());
		}
		return builder.toString();
	}

	public int size() {
		return this.history.size();
	}

	public int getErrorCount() {
		return this.errorCount;
	}

	public String getLastError() {
		return this.lastError;
	}

	public String getActiveGoal() {
		return this.activeGoal;
	}

	public String getSpeedMode() {
		return this.speedMode;
	}

	public float getHazardScore() {
		return this.hazardScore;
	}

	public double getTargetX() {
		return this.targetX;
	}

	public double getTargetY() {
		return this.targetY;
	}

	public double getTargetZ() {
		return this.targetZ;
	}

	// ------------------------------------------------------------------
	// JSON dump
	// ------------------------------------------------------------------

	/** Builds the {@code logs/companion-debug.json} document for this companion. */
	public String buildJson(CompanionEntity companion) {
		StringBuilder builder = new StringBuilder(4096);
		builder.append("{\n");
		builder.append("  \"generatedAt\": ").append(System.currentTimeMillis()).append(",\n");

		builder.append("  \"companion\": {");
		builder.append("\"name\": ").append(quote(companion.getName().getString()));
		builder.append(", \"uuid\": ").append(quote(companion.getStringUUID()));
		builder.append(", \"pos\": [").append(companion.getX()).append(", ")
				.append(companion.getY()).append(", ").append(companion.getZ()).append(']');
		builder.append(", \"health\": ").append(companion.getHealth());
		builder.append(", \"maxHealth\": ").append(companion.getMaxHealth());
		builder.append(", \"personality\": ").append(quote(companion.getPersonality().key));
		builder.append(", \"emote\": ").append(quote(companion.getEmote().name()));
		builder.append("},\n");

		builder.append("  \"state\": {");
		builder.append("\"activeGoal\": ").append(quote(this.activeGoal));
		builder.append(", \"speedMode\": ").append(quote(this.speedMode));
		builder.append(", \"hazardScore\": ").append(this.hazardScore);
		if (Double.isNaN(this.targetX)) {
			builder.append(", \"target\": null");
		} else {
			builder.append(", \"target\": [").append(this.targetX).append(", ")
					.append(this.targetY).append(", ").append(this.targetZ).append(']');
		}
		builder.append(", \"onGround\": ").append(companion.onGround());
		builder.append(", \"sprinting\": ").append(companion.isSprinting());
		builder.append("},\n");

		builder.append("  \"errors\": {\"count\": ").append(this.errorCount)
				.append(", \"last\": ").append(quote(this.lastError)).append("},\n");

		List<String> surroundings = HazardScanner.describeSurroundings(companion.level(), companion.blockPosition());
		builder.append("  \"nearbyHazards\": [");
		for (int i = 0; i < surroundings.size(); i++) {
			if (i > 0) {
				builder.append(", ");
			}
			builder.append(quote(surroundings.get(i)));
		}
		builder.append("],\n");

		builder.append("  \"decisions\": [");
		boolean first = true;
		for (Entry entry : this.history) {
			if (!first) {
				builder.append(',');
			}
			first = false;
			builder.append("\n    {\"tick\": ").append(entry.tick())
					.append(", \"type\": ").append(quote(entry.type()))
					.append(", \"message\": ").append(quote(entry.message()))
					.append('}');
		}
		if (!this.history.isEmpty()) {
			builder.append('\n').append("  ");
		}
		builder.append("]\n}\n");
		return builder.toString();
	}

	private static String quote(String value) {
		if (value == null) {
			return "null";
		}
		StringBuilder builder = new StringBuilder(value.length() + 2).append('"');
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			switch (c) {
				case '"' -> builder.append("\\\"");
				case '\\' -> builder.append("\\\\");
				case '\n' -> builder.append("\\n");
				case '\r' -> builder.append("\\r");
				case '\t' -> builder.append("\\t");
				default -> {
					if (c < 0x20) {
						builder.append(String.format("\\u%04x", (int) c));
					} else {
						builder.append(c);
					}
				}
			}
		}
		return builder.append('"').toString();
	}
}
