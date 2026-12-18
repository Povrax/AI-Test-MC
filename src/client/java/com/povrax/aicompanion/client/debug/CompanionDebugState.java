package com.povrax.aicompanion.client.debug;

import com.povrax.aicompanion.network.CompanionNetwork;

/**
 * Client-side home of the F8 debug overlay: whether the stream is enabled and
 * the latest sample the server pushed. Cleared on disconnect.
 */
public final class CompanionDebugState {
	private static volatile boolean enabled = false;
	private static volatile CompanionNetwork.CompanionDebugPayload latest = null;

	private CompanionDebugState() {
	}

	public static boolean isEnabled() {
		return enabled;
	}

	public static void setEnabled(boolean value) {
		enabled = value;
		if (!value) {
			latest = null;
		}
	}

	public static CompanionNetwork.CompanionDebugPayload latest() {
		return latest;
	}

	public static void setLatest(CompanionNetwork.CompanionDebugPayload payload) {
		latest = payload;
	}

	public static void clear() {
		enabled = false;
		latest = null;
	}
}
