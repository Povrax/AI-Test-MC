package com.povrax.aicompanion.entity;

import java.util.Locale;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

/**
 * The companion's temperament. It colours both the things it says and the way it
 * reacts physically (via {@link CompanionEmote}).
 */
public enum CompanionPersonality {
	/** Warm, upbeat and always eager to help. */
	CHEERFUL(0xD7A86E, ChatFormatting.YELLOW, CompanionEmote.HAPPY, "cheerful"),
	/** Dry, snarky and fond of deadpan remarks. */
	GRUMPY(0x7A6C5D, ChatFormatting.DARK_GRAY, CompanionEmote.ANNOYED, "grumpy"),
	/** Calm, thoughtful and precise. */
	CALM(0x8FA9B8, ChatFormatting.AQUA, CompanionEmote.THINKING, "calm"),
	/** Bouncy, excitable and quick to show off. */
	PLUCKY(0xD86F6F, ChatFormatting.RED, CompanionEmote.EXCITED, "plucky");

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
