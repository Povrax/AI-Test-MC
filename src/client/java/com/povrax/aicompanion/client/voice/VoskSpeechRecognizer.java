package com.povrax.aicompanion.client.voice;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.TargetDataLine;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Optional microphone capture + offline speech-to-text using Vosk.
 *
 * <p>Everything native runs on a single daemon worker thread; the Minecraft
 * render thread only polls {@link #pollText()}. If Vosk or its native library
 * is missing on this platform, the failure is caught and reported as an error
 * instead of crashing the game, and typing in chat keeps working.
 */
public final class VoskSpeechRecognizer implements AutoCloseable {
	public static final int SAMPLE_RATE = 16000;

	private static final AudioFormat FORMAT = new AudioFormat(SAMPLE_RATE, 16, 1, true, false);
	private static final DataLine.Info LINE_INFO = new DataLine.Info(TargetDataLine.class, FORMAT);

	public enum State {
		IDLE, LOADING, LISTENING, ERROR
	}

	private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
		Thread thread = new Thread(runnable, "AI-Companion-Vosk");
		thread.setDaemon(true);
		return thread;
	});

	private final AtomicBoolean running = new AtomicBoolean(false);
	private final AtomicBoolean cancelled = new AtomicBoolean(false);

	private volatile State state = State.IDLE;
	private volatile String lastError = "";
	private volatile String pendingComplete = null;
	private volatile String partial = "";

	public State getState() {
		return this.state;
	}

	public String getLastError() {
		return this.lastError;
	}

	public String getPartial() {
		return this.partial;
	}

	/** Returns and clears the latest complete recognition result, if any. */
	public String pollText() {
		String text = this.pendingComplete;
		if (text != null) {
			this.pendingComplete = null;
		}
		return text;
	}

	public boolean isListening() {
		return this.state == State.LISTENING;
	}

	/**
	 * Starts listening with the given Vosk model directory (must contain the
	 * {@code am} and {@code conf} folders). Never blocks.
	 */
	public synchronized void start(Path modelDirectory) {
		this.stop();
		if (modelDirectory == null || !Files.isDirectory(modelDirectory.resolve("am")) || !Files.isDirectory(modelDirectory.resolve("conf"))) {
			this.fail("Missing Vosk model at " + modelDirectory);
			return;
		}
		this.cancelled.set(false);
		this.running.set(true);
		this.state = State.LOADING;
		this.lastError = "";
		Path absolute = modelDirectory.toAbsolutePath();

		this.worker.execute(() -> {
			try {
				org.vosk.Model model = new org.vosk.Model(absolute.toString());
				try {
					org.vosk.Recognizer recognizer = new org.vosk.Recognizer(model, SAMPLE_RATE);
					try {
						TargetDataLine line = (TargetDataLine) AudioSystem.getLine(LINE_INFO);
						line.open(FORMAT, 8192);
						try {
							line.start();
							this.state = State.LISTENING;
							byte[] buffer = new byte[4096];
							while (!this.cancelled.get()) {
								int count = line.read(buffer, 0, buffer.length);
								if (count <= 0) {
									if (!line.isOpen()) {
										throw new IllegalStateException("Microphone capture stopped");
									}
									continue;
								}
								boolean complete = recognizer.acceptWaveForm(buffer, count);
								String json = complete ? recognizer.getResult() : recognizer.getPartialResult();
								String field = complete ? "text" : "partial";
								try {
									JsonObject object = JsonParser.parseString(json).getAsJsonObject();
									if (object.has(field)) {
										String value = object.get(field).getAsString();
										if (complete) {
											if (!value.isBlank()) {
												this.pendingComplete = value;
											}
											this.partial = "";
										} else {
											this.partial = value;
										}
									}
								} catch (RuntimeException parseFailure) {
									// Malformed engine JSON: ignore this frame.
								}
							}
						} finally {
							line.stop();
							line.close();
						}
					} finally {
						recognizer.close();
					}
				} finally {
					model.close();
				}
			} catch (Exception | LinkageError problem) {
				if (!this.cancelled.get()) {
					this.fail(problem.getClass().getSimpleName() + ": " + problem.getMessage());
				}
			} finally {
				this.running.set(false);
				if (this.state == State.LISTENING || this.state == State.LOADING) {
					this.state = State.IDLE;
				}
			}
		});
	}

	private void fail(String message) {
		this.lastError = message == null ? "Unknown error" : message;
		this.state = State.ERROR;
	}

	public synchronized void stop() {
		this.cancelled.set(true);
		this.running.set(false);
		if (this.state == State.LISTENING || this.state == State.LOADING) {
			this.state = State.IDLE;
		}
		this.partial = "";
	}

	@Override
	public void close() {
		this.stop();
		this.worker.shutdownNow();
	}
}
