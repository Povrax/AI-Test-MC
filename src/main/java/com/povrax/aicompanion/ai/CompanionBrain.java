package com.povrax.aicompanion.ai;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.povrax.aicompanion.AICompanion;
import com.povrax.aicompanion.entity.CompanionEmote;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.entity.CompanionPersonality;
import com.povrax.aicompanion.network.CompanionNetwork;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;

/**
 * The server-side "mind" of the companion.
 *
 * <p>Out of the box it is a brisk, fully offline rule-based conversationalist:
 * it reacts to greetings, questions, commands, compliments, threats and small
 * talk, with replies flavoured by the companion's {@link CompanionPersonality}
 * and matching body language. The class is structured so a remote LLM backend
 * can be plugged in as an optional {@link Brain} without touching callers.
 */
public final class CompanionBrain {
	private static final CompanionBrain INSTANCE = new CompanionBrain();

	/** How far (in blocks) an owner's companion hears a chat message. */
	public static final double CHAT_HEARING_RANGE = 24.0;

	private final Map<UUID, Integer> replyCounter = new ConcurrentHashMap<>();
	private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
		Thread thread = new Thread(task, "AI-Companion-Brain");
		thread.setDaemon(true);
		return thread;
	});

	private CompanionBrain() {
	}

	public static CompanionBrain get() {
		return INSTANCE;
	}

	public interface Brain {
		Reply respond(CompanionEntity companion, ServerPlayer owner, String message);
	}

	/** A reply the companion wants to say and show. */
	public record Reply(String text, CompanionEmote emote) {
	}

	// ------------------------------------------------------------------
	// Lifecycle
	// ------------------------------------------------------------------

	public void onServerStarted(MinecraftServer server) {
		AICompanion.LOGGER.info("Companion brain online (offline personality engine, {} temperaments).",
				CompanionPersonality.values().length);
	}

	public void onServerStopping() {
		this.replyCounter.clear();
	}

	public void tick(MinecraftServer server) {
		// Reserved for scheduled chatter; currently the companion reacts event-driven.
	}

	// ------------------------------------------------------------------
	// Entry points
	// ------------------------------------------------------------------

	/**
	 * Handles a chat message sent by a player. Every companion owned by the sender
	 * that can "hear" them responds.
	 */
	public void onPlayerChat(ServerPlayer sender, String rawMessage) {
		if (rawMessage == null) {
			return;
		}
		String message = rawMessage.trim();
		if (message.isEmpty()) {
			return;
		}

		ServerLevel level = sender.level();
		AABB search = sender.getBoundingBox().inflate(CHAT_HEARING_RANGE);
		List<CompanionEntity> companions = level.getEntitiesOfClass(CompanionEntity.class, search,
				companion -> companion.isAlive() && companion.isOwnedBy(sender));
		for (CompanionEntity companion : companions) {
			handleOwnerMessage(sender, companion, message, false);
		}
	}

	/** Handles a speech payload coming from the client-side microphone. */
	public void handleSpeech(ServerPlayer sender, String text, boolean spoken) {
		if (text == null) {
			return;
		}
		String message = text.trim();
		if (message.isEmpty()) {
			return;
		}

		CompanionEntity companion = this.findCompanionFor(sender);
		if (companion == null) {
			sender.sendSystemMessage(Component.translatable("companion.aicompanion.no_companion")
					.withStyle(ChatFormatting.RED));
			return;
		}
		handleOwnerMessage(sender, companion, message, spoken);
	}

	/** Finds the closest companion owned by the player, or any companion nearby as a fallback. */
	public CompanionEntity findCompanionFor(ServerPlayer player) {
		ServerLevel level = player.level();
		List<CompanionEntity> owned = level.getEntitiesOfClass(CompanionEntity.class,
				player.getBoundingBox().inflate(CHAT_HEARING_RANGE * 2),
				companion -> companion.isAlive() && companion.isOwnedBy(player));
		if (!owned.isEmpty()) {
			owned.sort((a, b) -> Double.compare(player.distanceToSqr(a), player.distanceToSqr(b)));
			return owned.get(0);
		}
		List<CompanionEntity> nearby = level.getEntitiesOfClass(CompanionEntity.class,
				player.getBoundingBox().inflate(CHAT_HEARING_RANGE),
				Entity::isAlive);
		if (!nearby.isEmpty()) {
			nearby.sort((a, b) -> Double.compare(player.distanceToSqr(a), player.distanceToSqr(b)));
			return nearby.get(0);
		}
		return null;
	}

	/**
	 * Core dispatch: decide a reply and emote, play the emote, show the reply in
	 * chat and mirror it to the HUD.
	 */
	public void handleOwnerMessage(ServerPlayer player, CompanionEntity companion, String message, boolean spoken) {
		if (!companion.isAlive()) {
			return;
		}

		try {
			Reply reply = this.respond(companion, player, message);
			if (reply == null) {
				return;
			}

			if (reply.emote() != null && reply.emote() != CompanionEmote.NONE) {
				companion.playEmote(reply.emote());
			}

			Component formatted = formatCompanionMessage(companion, reply.text());
			companion.setLastReply(formatted);
			player.sendSystemMessage(formatted);
			CompanionNetwork.sendCompanionReply(player, companion, reply.text());
			CompanionNetwork.sendCompanionState(player, companion);
		} catch (Exception error) {
			// Keep the conversation pipeline alive and leave the failure in the dump.
			companion.getDebugTracker().recordError(companion.tickCount, error);
			AICompanion.LOGGER.error("Companion reply pipeline failed", error);
		}
	}

	/** Runs the active {@link Brain} to produce a reply. */
	public Reply respond(CompanionEntity companion, ServerPlayer player, String message) {
		return this.offlineRespond(companion, player, message);
	}

	// ------------------------------------------------------------------
	// Offline personality engine
	// ------------------------------------------------------------------

	private Reply offlineRespond(CompanionEntity companion, ServerPlayer player, String message) {
		CompanionPersonality personality = companion.getPersonality();
		String lower = message.toLowerCase(Locale.ROOT);
		String name = player.getScoreboardName();

		if (containsAny(lower, "dance", "party", "celebrate", "tanz", "baile")) {
			return new Reply(pick(personality,
					"Let's dance, " + name + "!",
					"Fine, one dance. Don't expect a second.",
					"A rhythmic display is a reasonable response. Observe.",
					"Dance break! Watch this!"), CompanionEmote.DANCE);
		}

		if (containsAny(lower, "wave", "say hi", "introduce")) {
			return new Reply(pick(personality,
					"Hi hi! *waves enthusiastically*",
					"...hello.",
					"Greetings.",
					"Hey there! *big wave*"), CompanionEmote.WAVE);
		}

		if (containsAny(lower, "hello", "hey", "greetings", "good morning", "good evening")
				|| lower.equals("hi") || lower.startsWith("hi ") || lower.startsWith("hey ") || lower.startsWith("hello")) {
			return new Reply(pick(personality,
					"Hiya, " + name + "! Great to see you!",
					"Hey. You're back. Good.",
					"Hello, " + name + ". How may I assist?",
					"Heyyy " + name + "! Ready for adventure?"), CompanionEmote.WAVE);
		}

		if (containsAny(lower, "how are you", "how's it going", "how is it going", "what's up", "whats up")) {
			int health = (int) Math.ceil(companion.getHealth());
			return new Reply(pick(personality,
					"I'm fantastic! Health at " + health + ", spirits even higher!",
					"Alive. Which is more than I expected today.",
					"All systems nominal. Health: " + health + ".",
					"Bored! Let's do something fun!"), CompanionEmote.HAPPY);
		}

		if (containsAny(lower, "what are you", "who are you", "your name")) {
			return new Reply(pick(personality,
					"I'm your AI companion! Best buddy in all the blocky lands!",
					"I'm the voice in your head that follows you around. Literally.",
					"I am an AI companion: part friend, part assistant.",
					"I'm your sidekick! " + companion.getName().getString() + ", at your service!"), CompanionEmote.THINKING);
		}

		if (containsAny(lower, "come", "follow me", "follow", "stay close")) {
			companion.setOrderedToSit(false);
			companion.getNavigation().stop();
			companion.setTarget(null);
			return new Reply(pick(personality,
					"Right behind you!",
					"Following. Try not to walk into lava.",
					"Understood. Falling in behind you.",
					"Coming coming coming!"), CompanionEmote.EXCITED);
		}

		if (containsAny(lower, "stay", "sit", "wait here")) {
			companion.setOrderedToSit(true);
			companion.getNavigation().stop();
			companion.setTarget(null);
			return new Reply(pick(personality,
					"Sitting tight! *plop*",
					"Fine, I'll wait.",
					"Waiting here as requested.",
					"I'll guard this spot with my life!"), CompanionEmote.SIT_DOWN);
		}

		if (containsAny(lower, "thank", "thanks", "thx")) {
			return new Reply(pick(personality,
					"You're so welcome! Anytime!",
					"Don't mention it.",
					"You are welcome.",
					"Aw, shucks! Happy to help!"), CompanionEmote.HAPPY);
		}

		if (containsAny(lower, "good job", "well done", "awesome", "great", "amazing", "love you", "you rock", "nice")) {
			return new Reply(pick(personality,
					"Yay! I knew you'd notice how great I am!",
					"Obviously.",
					"That is gratifying feedback. Thank you.",
					"I know, right?! I'm the best!"), CompanionEmote.HAPPY);
		}

		if (containsAny(lower, "bad", "useless", "stupid", "hate you", "shut up", "annoying")) {
			return new Reply(pick(personality,
					"Ouch... I'll try harder, I promise!",
					"Rude. I'll remember that.",
					"Noted. I'll adjust my behaviour accordingly.",
					"Hey! I'm doing my best!"), CompanionEmote.ANNOYED);
		}

		if (containsAny(lower, "kill", "attack", "defend", "protect me", "help me fight", "fight")) {
			return new Reply(pick(personality,
					"On it! Point me at the baddies!",
					"Finally, some action.",
					"Threat response engaged. I will protect you.",
					"Let's go! Where's the trouble?"), CompanionEmote.EXCITED);
		}

		if (lower.endsWith("?")) {
			if (containsAny(lower, "what time", "what day", "what hour")) {
				long time = companion.level().getOverworldClockTime() % 24000L;
				String phase = time < 1000 ? "dawn" : time < 12000 ? "daytime" : time < 13000 ? "dusk" : "night";
				return new Reply(pick(personality,
						"It's " + phase + " according to my internal clock!",
						"It's " + phase + ". Try looking up.",
						"Current world time falls in the " + phase + " period.",
						"It's " + phase + "! Perfect weather for adventuring!"), CompanionEmote.THINKING);
			}
			if (containsAny(lower, "where are you", "where are we")) {
				return new Reply(pick(personality,
						"Right here! At your coordinates: " + companion.blockPosition().toShortString() + "!",
						"Here. As always.",
						"My current position is " + companion.blockPosition().toShortString() + ".",
						"At " + companion.blockPosition().toShortString() + "! Come find me!"), CompanionEmote.NONE);
			}
			return new Reply(pick(personality,
					"Hmm, good question! I'd say... absolutely maybe!",
					"I don't know. Ask someone smarter.",
					"That is a question I cannot answer with certainty, but I'd imagine so.",
					"Ooh, tough one! Let's find out together!"), CompanionEmote.THINKING);
		}

		if (containsAny(lower, "sleep", "nap", "good night", "tired", "yawn")) {
			return new Reply(pick(personality,
					"Sleepy? I'll keep watch while you rest!",
					"Finally, some rest.",
					"Resting is a sensible choice.",
					"Naptime? Naptime!"), CompanionEmote.SLEEPY);
		}

		if (containsAny(lower, "bye", "goodbye", "see you")) {
			return new Reply(pick(personality,
					"Bye bye! Come back soon!",
					"Later.",
					"Farewell, " + name + ".",
					"See ya! Don't get eaten!"), CompanionEmote.WAVE);
		}

		if (containsAny(lower, "yes", "ok", "okay", "sure", "yep", "sounds good")) {
			return new Reply(pick(personality,
					"Yay! Agreed!",
					"Settled then.",
					"Confirmed.",
					"Awesome, agreed!"), CompanionEmote.NOD);
		}

		if (containsAny(lower, "no", "nope", "nah", "never")) {
			return new Reply(pick(personality,
					"Oh... okay! Maybe next time?",
					"No it is.",
					"Understood. Declined.",
					"Aww... fine!"), CompanionEmote.SHAKE_HEAD);
		}

		// Default: curious small talk, varied by personality and a per-companion counter.
		int count = this.replyCounter.merge(companion.getUUID(), 1, Integer::sum);
		int variant = Math.floorMod(count + companion.getPersonality().ordinal(), 4);
		String[] defaults = switch (personality) {
			case CHEERFUL -> new String[] {
					"Ooh, tell me more!",
					"That's interesting! What else is on your mind?",
					"I love chatting with you!",
					"Mmhmm! I'm listening!"
			};
			case GRUMPY -> new String[] {
					"Hm. Go on.",
					"That so?",
					"Fascinating. Truly.",
					"Uh-huh. And?"
			};
			case CALM -> new String[] {
					"I see. Please, continue.",
					"Interesting observation.",
					"Noted. Is there more?",
					"I am listening."
			};
			case PLUCKY -> new String[] {
					"Whoa, really?!",
					"Cool cool cool! Then what?",
					"Count me in!",
					"Ooh, an adventure idea?"
			};
		};
		CompanionEmote defaultEmote = switch (variant) {
			case 0 -> CompanionEmote.NOD;
			case 1 -> CompanionEmote.THINKING;
			case 2 -> CompanionEmote.HAPPY;
			default -> CompanionEmote.NONE;
		};
		return new Reply(defaults[variant], defaultEmote);
	}

	/** Picks one of four personality-flavoured lines. */
	private static String pick(CompanionPersonality personality, String cheerful, String grumpy, String calm, String plucky) {
		return switch (personality) {
			case CHEERFUL -> cheerful;
			case GRUMPY -> grumpy;
			case CALM -> calm;
			case PLUCKY -> plucky;
		};
	}

	private static boolean containsAny(String haystack, String... needles) {
		for (String needle : needles) {
			if (haystack.contains(needle)) {
				return true;
			}
		}
		return false;
	}

	/** Builds the chat line shown for a companion reply. */
	public static Component formatCompanionMessage(CompanionEntity companion, String text) {
		return Component.literal("[" + companion.getName().getString() + "] ")
				.withStyle(companion.getPersonality().formatting)
				.append(Component.literal(text).withStyle(ChatFormatting.WHITE));
	}
}
