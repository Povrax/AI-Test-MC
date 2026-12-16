package com.povrax.aicompanion.entity;

import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Pose;

/**
 * Physical reactions ("body language") the companion can play. Each emote maps
 * to a short procedural animation in {@link CompanionAnimations} and a pose.
 */
public enum CompanionEmote {
	NONE(Pose.STANDING, 0, null),
	HAPPY(Pose.STANDING, 48.0F, SoundEvents.PLAYER_LEVELUP),
	WAVE(Pose.STANDING, 36.0F, null),
	DANCE(Pose.STANDING, 72.0F, null),
	NOD(Pose.STANDING, 18.0F, null),
	SHAKE_HEAD(Pose.STANDING, 24.0F, null),
	THINKING(Pose.STANDING, 48.0F, null),
	EXCITED(Pose.STANDING, 30.0F, null),
	ANNOYED(Pose.STANDING, 36.0F, null),
	SIT_DOWN(Pose.SITTING, 2400.0F, null),
	CROUCH_SNEAK(Pose.CROUCHING, 100.0F, null),
	JUMP_FOR_JOY(Pose.STANDING, 24.0F, null),
	BOW(Pose.STANDING, 30.0F, null),
	SLEEPY(Pose.SLEEPING, 3600.0F, null);

	/** Pose the companion holds while this emote plays. */
	public final Pose pose;
	/** How long the emote lasts, in ticks. */
	public final float durationTicks;
	/** Optional one-shot sound played when the emote starts. */
	public final SoundEvent sound;

	CompanionEmote(Pose pose, float durationTicks, SoundEvent sound) {
		this.pose = pose;
		this.durationTicks = durationTicks;
		this.sound = sound;
	}

	public static CompanionEmote byOrdinal(int ordinal) {
		CompanionEmote[] values = values();
		return ordinal >= 0 && ordinal < values.length ? values[ordinal] : NONE;
	}

	/**
	 * Emote that best expresses a free-form mood word or sentence. Used by the
	 * offline brain and by the {@code /companion emote} command.
	 */
	public static CompanionEmote fromMood(String text) {
		if (text == null || text.isBlank()) {
			return NONE;
		}
		String lower = text.toLowerCase();
		if (containsAny(lower, "dance", "party", "celebrate", "tanz", "baile")) {
			return DANCE;
		}
		if (containsAny(lower, "wave", "hello", "hi ", "hey", "greet", "wink", "salut", "hola")) {
			return WAVE;
		}
		if (containsAny(lower, "jump", "yay", "woohoo", "excite", "hype", "spring")) {
			return JUMP_FOR_JOY;
		}
		if (containsAny(lower, "happy", "glad", "great", "awesome", "love", "joy", "thanks", "thank you")) {
			return HAPPY;
		}
		if (containsAny(lower, "think", "hmm", "wonder", "curious", "maybe", "ponder", "consider")) {
			return THINKING;
		}
		if (containsAny(lower, "angry", "annoy", "grr", "hate", "ugh", "grumpy", "mad", "bossy")) {
			return ANNOYED;
		}
		if (containsAny(lower, "tired", "sleep", "yawn", "nap", "bed", "rest", "dream")) {
			return SLEEPY;
		}
		if (containsAny(lower, "bow", "respect", "honour", "honor")) {
			return BOW;
		}
		if (containsAny(lower, "sneak", "hide", "crouch", "shh", "quiet")) {
			return CROUCH_SNEAK;
		}
		if (containsAny(lower, "no", "nope", "nah", "never", "disagree")) {
			return SHAKE_HEAD;
		}
		if (containsAny(lower, "yes", "ok", "sure", "agree", "nod", "yep")) {
			return NOD;
		}
		if (containsAny(lower, "sit", "stay", "wait")) {
			return SIT_DOWN;
		}
		return NONE;
	}

	private static boolean containsAny(String haystack, String... needles) {
		for (String needle : needles) {
			if (haystack.contains(needle)) {
				return true;
			}
		}
		return false;
	}
}
