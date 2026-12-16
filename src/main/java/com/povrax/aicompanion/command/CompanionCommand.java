package com.povrax.aicompanion.command;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.povrax.aicompanion.ai.CompanionBrain;
import com.povrax.aicompanion.ai.cookie.TestCookie;
import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.entity.CompanionEmote;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.entity.CompanionPersonality;
import com.povrax.aicompanion.registry.ModEntities;

import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.item.ItemStack;

/**
 * {@code /companion ...}: summon a companion, talk to it, make it emote, change
 * its personality or ask it to come / sit.
 */
public final class CompanionCommand {
	private CompanionCommand() {
	}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("companion")
				.requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
				.then(Commands.literal("summon").executes(CompanionCommand::summon))
				.then(Commands.literal("say")
						.then(Commands.argument("message", StringArgument.greedyString())
								.executes(CompanionCommand::say)))
				.then(Commands.literal("emote")
						.then(Commands.argument("emote", StringArgument.word())
								.suggests(SuggestionProviders.serverOnly((server, context, builder) -> {
									for (CompanionEmote emote : CompanionEmote.values()) {
										builder.suggest(emote.name().toLowerCase());
									}
									return builder.buildFuture();
								}))
								.executes(CompanionCommand::emote)))
				.then(Commands.literal("personality")
						.then(Commands.argument("personality", StringArgument.word())
								.suggests(SuggestionProviders.serverOnly((server, context, builder) -> {
									for (CompanionPersonality personality : CompanionPersonality.values()) {
										builder.suggest(personality.key);
									}
									return builder.buildFuture();
								}))
								.executes(CompanionCommand::personality)))
				.then(Commands.literal("come").executes(CompanionCommand::come))
				.then(Commands.literal("sit").executes(CompanionCommand::sit))
				.then(Commands.literal("status").executes(CompanionCommand::status))
				.then(Commands.literal("debug")
						.then(Commands.literal("dump").executes(CompanionCommand::debugDump)))
				.then(Commands.literal("test")
						.then(Commands.literal("cookie").executes(CompanionCommand::testCookie))));
	}

	private static int summon(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		CommandSourceStack source = context.getSource();
		ServerPlayer player = source.getPlayerOrException();
		ServerLevel level = source.getLevel();
		CompanionEntity companion = ModEntities.COMPANION.create(level, EntitySpawnReason.COMMAND);
		if (companion == null) {
			source.sendFailure(Component.translatable("companion.aicompanion.summon_failed"));
			return 0;
		}
		companion.snapTo(player.getX() + 2.0, player.getY(), player.getZ(), player.getYRot(), 0.0F);
		companion.tame(player);
		companion.setOrderedToSit(true);
		companion.playEmote(CompanionEmote.HAPPY);
		level.addFreshEntity(companion);
		source.sendSuccess(() -> Component.translatable("companion.aicompanion.summoned", companion.getName()), true);
		CompanionBrain.get().handleOwnerMessage(player, companion, "hello", false);
		return 1;
	}

	private static int say(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		CommandSourceStack source = context.getSource();
		ServerPlayer player = source.getPlayerOrException();
		String message = StringArgument.getString(context, "message");
		CompanionEntity companion = CompanionBrain.get().findCompanionFor(player);
		if (companion == null) {
			source.sendFailure(Component.translatable("companion.aicompanion.no_companion"));
			return 0;
		}
		CompanionBrain.get().handleOwnerMessage(player, companion, message, false);
		return 1;
	}

	private static int emote(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		CommandSourceStack source = context.getSource();
		ServerPlayer player = source.getPlayerOrException();
		String raw = StringArgument.getString(context, "emote");
		CompanionEmote emote = CompanionEmote.fromMood(raw);
		if (emote == CompanionEmote.NONE) {
			try {
				emote = CompanionEmote.valueOf(raw.toUpperCase());
			} catch (IllegalArgumentException ignored) {
				emote = CompanionEmote.NONE;
			}
		}
		if (emote == CompanionEmote.NONE) {
			source.sendFailure(Component.translatable("companion.aicompanion.unknown_emote", raw));
			return 0;
		}
		CompanionEntity companion = CompanionBrain.get().findCompanionFor(player);
		if (companion == null) {
			source.sendFailure(Component.translatable("companion.aicompanion.no_companion"));
			return 0;
		}
		final CompanionEmote chosen = emote;
		companion.playEmote(chosen);
		source.sendSuccess(() -> Component.translatable("companion.aicompanion.emote", companion.getName(), chosen.name().toLowerCase()), true);
		return 1;
	}

	private static int personality(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		CommandSourceStack source = context.getSource();
		ServerPlayer player = source.getPlayerOrException();
		String raw = StringArgument.getString(context, "personality");
		CompanionPersonality personality = CompanionPersonality.byName(raw);
		if (personality == null) {
			source.sendFailure(Component.translatable("companion.aicompanion.unknown_personality", raw));
			return 0;
		}
		CompanionEntity companion = CompanionBrain.get().findCompanionFor(player);
		if (companion == null) {
			source.sendFailure(Component.translatable("companion.aicompanion.no_companion"));
			return 0;
		}
		companion.setPersonality(personality);
		companion.playEmote(personality.favouriteEmote);
		source.sendSuccess(() -> Component.translatable("companion.aicompanion.personality", companion.getName(), personality.displayName()), true);
		return 1;
	}

	private static int come(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		CommandSourceStack source = context.getSource();
		ServerPlayer player = source.getPlayerOrException();
		CompanionEntity companion = CompanionBrain.get().findCompanionFor(player);
		if (companion == null) {
			source.sendFailure(Component.translatable("companion.aicompanion.no_companion"));
			return 0;
		}
		companion.setOrderedToSit(false);
		companion.getNavigation().stop();
		companion.playEmote(CompanionEmote.WAVE);
		source.sendSuccess(() -> Component.translatable("companion.aicompanion.come", companion.getName()), true);
		return 1;
	}

	private static int sit(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		CommandSourceStack source = context.getSource();
		ServerPlayer player = source.getPlayerOrException();
		CompanionEntity companion = CompanionBrain.get().findCompanionFor(player);
		if (companion == null) {
			source.sendFailure(Component.translatable("companion.aicompanion.no_companion"));
			return 0;
		}
		companion.setOrderedToSit(true);
		companion.getNavigation().stop();
		companion.playEmote(CompanionEmote.SIT_DOWN);
		source.sendSuccess(() -> Component.translatable("companion.aicompanion.sit", companion.getName()), true);
		return 1;
	}

	private static int status(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		CommandSourceStack source = context.getSource();
		ServerPlayer player = source.getPlayerOrException();
		CompanionEntity companion = CompanionBrain.get().findCompanionFor(player);
		if (companion == null) {
			source.sendFailure(Component.translatable("companion.aicompanion.no_companion"));
			return 0;
		}
		source.sendSuccess(() -> Component.translatable("companion.aicompanion.status",
				companion.getName(),
				companion.getPersonality().displayName(),
				companion.getEmote().name().toLowerCase(),
				Math.round(companion.getHealth()),
				Math.round(player.distanceTo(companion))), false);
		return 1;
	}

	/**
	 * {@code /companion debug dump}: writes the companion's decision log, live
	 * state, hazard scan and captured errors to {@code logs/companion-debug.json}
	 * so the player can hand the file over for diagnosis.
	 */
	private static int debugDump(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		CommandSourceStack source = context.getSource();
		ServerPlayer player = source.getPlayerOrException();
		CompanionEntity companion = CompanionBrain.get().findCompanionFor(player);
		if (companion == null) {
			source.sendFailure(Component.translatable("companion.aicompanion.no_companion"));
			return 0;
		}
		try {
			CompanionDebugTracker tracker = companion.getDebugTracker();
			String json = tracker.buildJson(companion);
			Path file = source.getServer().getFile("logs/companion-debug.json");
			Files.createDirectories(file.getParent());
			Files.writeString(file, json, StandardCharsets.UTF_8);
			source.sendSuccess(() -> Component.translatable("companion.aicompanion.debug_dump",
					file.toAbsolutePath().toString(), tracker.size(), tracker.getErrorCount()), false);
			return 1;
		} catch (IOException error) {
			source.sendFailure(Component.translatable("companion.aicompanion.debug_dump_failed",
					String.valueOf(error.getMessage())));
			return 0;
		}
	}

	/**
	 * {@code /companion test cookie}: hands the player a glint-enchanted test
	 * cookie. Dropping it within 32 blocks of the companion makes it abandon
	 * following and path (or parkour) to the cookie's exact block position.
	 */
	private static int testCookie(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		CommandSourceStack source = context.getSource();
		ServerPlayer player = source.getPlayerOrException();
		ItemStack stack = TestCookie.create();
		if (!player.getInventory().add(stack)) {
			source.sendFailure(Component.translatable("companion.aicompanion.test_cookie_full"));
			return 0;
		}
		player.inventoryMenu.sendAllDataToRemote();
		source.sendSuccess(() -> Component.translatable("companion.aicompanion.test_cookie"), false);
		return 1;
	}
}
