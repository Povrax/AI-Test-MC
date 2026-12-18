package com.povrax.aicompanion.client;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import com.povrax.aicompanion.AICompanion;

import net.fabricmc.loader.api.FabricLoader;

/** Client-side settings, stored as JSON in {@code config/aicompanion.json}. */
public final class CompanionClientConfig {
	public enum VoiceLanguage {
		EN_US("en-us", "vosk-model-small-en-us-0.15"),
		ES("es", "vosk-model-small-es-0.42"),
		DE("de", "vosk-model-small-de-0.15"),
		FR("fr", "vosk-model-small-fr-0.22"),
		JA("ja", "vosk-model-small-ja-0.22");

		public final String folder;
		public final String suggestedModel;

		VoiceLanguage(String folder, String suggestedModel) {
			this.folder = folder;
			this.suggestedModel = suggestedModel;
		}

		public String label() {
			return "aicompanion.config.language." + this.name().toLowerCase();
		}
	}

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static CompanionClientConfig instance;

	public boolean showHud = true;
	public boolean showHudReply = true;
	public boolean voiceFeedbackToasts = true;
	public VoiceLanguage voiceLanguage = VoiceLanguage.EN_US;
	/** Optional explicit Vosk model directory. Empty means {@code config/aicompanion/models/<language>}. */
	public String modelPath = "";

	private CompanionClientConfig() {
	}

	public static CompanionClientConfig get() {
		if (instance == null) {
			instance = load();
		}
		return instance;
	}

	private static Path configFile() {
		return FabricLoader.getInstance().getConfigDir().resolve(AICompanion.MOD_ID + ".json");
	}

	/** Directory the Vosk model for the selected language is expected in. */
	public Path resolvedModelDirectory() {
		if (this.modelPath != null && !this.modelPath.isBlank()) {
			return Path.of(this.modelPath.trim());
		}
		return FabricLoader.getInstance().getConfigDir()
				.resolve(AICompanion.MOD_ID)
				.resolve("models")
				.resolve(this.voiceLanguage.folder);
	}

	private static CompanionClientConfig load() {
		Path file = configFile();
		if (Files.isRegularFile(file)) {
			try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
				CompanionClientConfig loaded = GSON.fromJson(reader, CompanionClientConfig.class);
				if (loaded != null) {
					if (loaded.voiceLanguage == null) {
						loaded.voiceLanguage = VoiceLanguage.EN_US;
					}
					if (loaded.modelPath == null) {
						loaded.modelPath = "";
					}
					return loaded;
				}
			} catch (IOException | JsonParseException problem) {
				AICompanion.LOGGER.warn("Could not read {}: {}", file, problem.toString());
			}
		}
		CompanionClientConfig fresh = new CompanionClientConfig();
		fresh.save();
		return fresh;
	}

	public void save() {
		Path file = configFile();
		try {
			Files.createDirectories(file.getParent());
			try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
				GSON.toJson(this, writer);
			}
		} catch (IOException problem) {
			AICompanion.LOGGER.warn("Could not write {}: {}", file, problem.toString());
		}
	}
}
