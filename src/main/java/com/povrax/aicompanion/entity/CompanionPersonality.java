package com.povrax.aicompanion.entity;

import java.util.Locale;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

/**
 * The companion's single unified identity (spec 3B item 1): every companion
 * is the one {@link #CHEERFUL} personality — the old GRUMPY / CALM / PLUCKY
 * variants are gone, and legacy saves carrying those names resolve back to
 * CHEERFUL through {@link #byName}. It still colours the things the
 * companion says and the way it reacts physically (via {@link CompanionEmote}).
 */
public enum CompanionPersonality {
	/** Warm, upbeat and always eager to help — the only companion identity. */
	CHEERFUL(0xD7A86E, ChatFormatting.YELLOW, CompanionEmote.HAPPY, "cheerful");

	public final int color;
	public final ChatFormatting formatting;
	public final CompanionEmote favouriteEmote;
	public final String key;

	CompanionPersonality(int color, ChatFormatting formatting, CompanionEmote favouriteEmote, String key) {
		this.color = color;
		this.formatting = formatting;
		this.favouriteEmote = favouriteEmote;
		this.key = key;
	}

	public static CompanionPersonality byOrdinal(int ordinal) {
		CompanionPersonality[] values = values();
		return ordinal >= 0 && ordinal < values.length ? values[ordinal] : CHEERFUL;
	}

	public static CompanionPersonality byName(String name) {
		if (name == null) {
			return null;
		}
		String normalized = name.toLowerCase(Locale.ROOT);
		for (CompanionPersonality personality : values()) {
			if (personality.key.equals(normalized) || personality.name().equalsIgnoreCase(name)) {
				return personality;
			}
		}
		return null;
	}

	public Component displayName() {
		return Component.translatable("personality.aicompanion." + this.key);
	}
}
