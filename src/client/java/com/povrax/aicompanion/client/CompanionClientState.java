package com.povrax.aicompanion.client;

import com.povrax.aicompanion.entity.CompanionEmote;
import com.povrax.aicompanion.entity.CompanionPersonality;

/** Latest companion information pushed by the server, read by the HUD. */
public final class CompanionClientState {
	private static volatile CompanionClientState latest;

	public final int entityId;
	public final String name;
	public final CompanionPersonality personality;
	public final CompanionEmote emote;
	public final float health;
	public final int distance;

	public volatile String replyText = "";
	public volatile String replyName = "";
	public volatile long replyTimestampMs = 0L;

	public CompanionClientState(int entityId, String name, int personalityOrdinal, int emoteOrdinal, float health, int distance) {
		this.entityId = entityId;
		this.name = name;
		this.personality = CompanionPersonality.byOrdinal(personalityOrdinal);
		this.emote = CompanionEmote.byOrdinal(emoteOrdinal);
		this.health = health;
		this.distance = distance;
	}

	public static CompanionClientState getLatest() {
		return latest;
	}

	public static void update(int entityId, String name, int personalityOrdinal, int emoteOrdinal, float health, int distance) {
		CompanionClientState previous = latest;
		CompanionClientState next = new CompanionClientState(entityId, name, personalityOrdinal, emoteOrdinal, health, distance);
		if (previous != null && previous.entityId == entityId) {
			next.replyText = previous.replyText;
			next.replyName = previous.replyName;
			next.replyTimestampMs = previous.replyTimestampMs;
		}
		latest = next;
	}

	public static void applyReply(String name, String message) {
		CompanionClientState current = latest;
		if (current == null) {
			current = new CompanionClientState(-1, name, CompanionPersonality.CHEERFUL.ordinal(), CompanionEmote.NONE.ordinal(), 0.0F, 0);
			latest = current;
		}
		current.replyName = name == null ? "" : name;
		current.replyText = message == null ? "" : message;
		current.replyTimestampMs = System.currentTimeMillis();
	}

	public static void clear() {
		latest = null;
	}
}
