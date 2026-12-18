package com.povrax.aicompanion.ai.debug;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

import com.povrax.aicompanion.ai.CompanionBrain;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.network.CompanionNetwork;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Server-side registry of players who toggled the F8 debug stream on. Every
 * {@value #STREAM_INTERVAL} ticks each subscriber receives a
 * {@link CompanionNetwork.CompanionDebugPayload} sample for their nearest
 * companion, which the client renders in the debug HUD overlay.
 */
public final class CompanionDebugSessions {
	private static final CompanionDebugSessions INSTANCE = new CompanionDebugSessions();
	private static final int STREAM_INTERVAL = 10;

	private final Map<UUID, Boolean> subscribers = new HashMap<>();
	private int counter = 0;

	private CompanionDebugSessions() {
	}

	public static CompanionDebugSessions get() {
		return INSTANCE;
	}

	public void set(ServerPlayer player, boolean enabled) {
		if (enabled) {
			this.subscribers.put(player.getUUID(), Boolean.TRUE);
		} else {
			this.subscribers.remove(player.getUUID());
		}
	}

	public void remove(UUID playerId) {
		this.subscribers.remove(playerId);
	}

	public void clear() {
		this.subscribers.clear();
	}

	public void tick(MinecraftServer server) {
		if (this.subscribers.isEmpty()) {
			return;
		}
		if (++this.counter % STREAM_INTERVAL != 0) {
			return;
		}
		for (Iterator<UUID> iterator = this.subscribers.keySet().iterator(); iterator.hasNext();) {
			UUID playerId = iterator.next();
			ServerPlayer player = server.getPlayerList().getPlayer(playerId);
			if (player == null) {
				iterator.remove();
				continue;
			}
			if (!ServerPlayNetworking.canSend(player, CompanionNetwork.CompanionDebugPayload.TYPE)) {
				continue;
			}
			CompanionEntity companion = CompanionBrain.get().findCompanionFor(player);
			if (companion != null && companion.isAlive()) {
				CompanionNetwork.sendCompanionDebug(player, companion);
			} else {
				CompanionNetwork.sendCompanionDebugAbsent(player);
			}
		}
	}
}
