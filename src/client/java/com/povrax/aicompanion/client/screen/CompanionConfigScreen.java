package com.povrax.aicompanion.client.screen;

import java.util.Arrays;

import com.mojang.serialization.Codec;
import com.povrax.aicompanion.client.CompanionClientConfig;

import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.network.chat.Component;

/**
 * Vanilla-styled options screen for the client settings: toggles the HUD card
 * and picks the language of the offline speech model.
 */
public final class CompanionConfigScreen extends OptionsSubScreen {
	private static final String KEY = "aicompanion.config.";

	private final CompanionClientConfig config;

	public CompanionConfigScreen(Screen parent) {
		super(parent, Minecraft.getInstance().options, Component.translatable(KEY + "title"));
		this.config = CompanionClientConfig.get();
	}

	@Override
	protected void addOptions() {
		this.list.addHeader(Component.translatable(KEY + "general"));
		this.list.addSmall(
				bool("showHud", this.config.showHud, value -> this.config.showHud = value),
				bool("showHudReply", this.config.showHudReply, value -> this.config.showHudReply = value));

		this.list.addHeader(Component.translatable(KEY + "voice"));
		this.list.addSmall(
				languageOption(),
				bool("voiceFeedbackToasts", this.config.voiceFeedbackToasts, value -> this.config.voiceFeedbackToasts = value));
	}

	@Override
	public void removed() {
		super.removed();
		this.config.save();
	}

	private static OptionInstance<Boolean> bool(String name, boolean initial, java.util.function.Consumer<Boolean> listener) {
		return OptionInstance.createBoolean(KEY + name, initial, value -> listener.accept(value));
	}

	private OptionInstance<CompanionClientConfig.VoiceLanguage> languageOption() {
		OptionInstance.Enum<CompanionClientConfig.VoiceLanguage> values = new OptionInstance.Enum<>(
				Arrays.asList(CompanionClientConfig.VoiceLanguage.values()),
				Codec.STRING.xmap(CompanionClientConfig.VoiceLanguage::valueOf, CompanionClientConfig.VoiceLanguage::name));
		return new OptionInstance<>(KEY + "voiceLanguage",
				OptionInstance.cachedConstantTooltip(Component.translatable(KEY + "voiceLanguage.tooltip")),
				(caption, value) -> Options.genericValueLabel(caption, Component.translatable(value.label())),
				values,
				this.config.voiceLanguage,
				value -> this.config.voiceLanguage = value);
	}
}
