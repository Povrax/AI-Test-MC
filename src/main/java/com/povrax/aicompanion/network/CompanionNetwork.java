package com.povrax.aicompanion.network;

import com.povrax.aicompanion.AICompanion;
import com.povrax.aicompanion.ai.CompanionBrain;
import com.povrax.aicompanion.entity.CompanionEntity;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;

/**
 * Small payload set that lets the client-side voice assistant talk to the
 * server-side brain and lets the server push companion status back to the HUD.
 */
public final class CompanionNetwork {
	private CompanionNetwork() {
	}

	/** Client → server: a spoken (or typed) sentence addressed to the companion. */
	public record SpeechPayload(String text, boolean spoken) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<SpeechPayload> TYPE = new CustomPacketPayload.Type<>(
				Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "speech"));
		public static final StreamCodec<RegistryFriendlyByteBuf, SpeechPayload> CODEC = StreamCodec.of(
				(buf, payload) -> {
					buf.writeUtf(payload.text(), 2048);
					buf.writeBoolean(payload.spoken());
				},
				buf -> new SpeechPayload(buf.readUtf(2048), buf.readBoolean()));

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** Server → client: one companion's state so the HUD can show it. */
	public record CompanionStatePayload(int entityId, String name, int personality, int emote, float health, int distance) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<CompanionStatePayload> TYPE = new CustomPacketPayload.Type<>(
				Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "companion_state"));
		public static final StreamCodec<RegistryFriendlyByteBuf, CompanionStatePayload> CODEC = StreamCodec.of(
				(buf, payload) -> {
					buf.writeVarInt(payload.entityId());
					buf.writeUtf(payload.name(), 256);
					buf.writeVarInt(payload.personality());
					buf.writeVarInt(payload.emote());
					buf.writeFloat(payload.health());
					buf.writeVarInt(payload.distance());
				},
				buf -> new CompanionStatePayload(buf.readVarInt(), buf.readUtf(256), buf.readVarInt(), buf.readVarInt(), buf.readFloat(), buf.readVarInt()));

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** Server → client: a chat line the companion produced, for the toast and HUD. */
	public record CompanionReplyPayload(String name, String message) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<CompanionReplyPayload> TYPE = new CustomPacketPayload.Type<>(
				Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "companion_reply"));
		public static final StreamCodec<RegistryFriendlyByteBuf, CompanionReplyPayload> CODEC = StreamCodec.of(
				(buf, payload) -> {
					buf.writeUtf(payload.name(), 256);
					buf.writeUtf(payload.message(), 1024);
				},
				buf -> new CompanionReplyPayload(buf.readUtf(256), buf.readUtf(1024)));

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	public static void registerPayloadTypes() {
		PayloadTypeRegistry.serverboundPlay().register(SpeechPayload.TYPE, SpeechPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(CompanionStatePayload.TYPE, CompanionStatePayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(CompanionReplyPayload.TYPE, CompanionReplyPayload.CODEC);
	}

	public static void registerServerReceivers() {
		ServerPlayNetworking.registerGlobalReceiver(SpeechPayload.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			if (player == null) {
				return;
			}
			context.server().execute(() -> CompanionBrain.get().handleSpeech(player, payload.text(), payload.spoken()));
		});
	}

	/** Pushes the HUD state for a companion to a player when the client can receive it. */
	public static void sendCompanionState(ServerPlayer player, CompanionEntity companion) {
		if (!ServerPlayNetworking.canSend(player, CompanionStatePayload.TYPE)) {
			return;
		}
		CompanionStatePayload payload = new CompanionStatePayload(
				companion.getId(),
				companion.getName().getString(),
				companion.getPersonality().ordinal(),
				companion.getEmote().ordinal(),
				companion.getHealth(),
				Math.round(player.distanceTo(companion)));
		ServerPlayNetworking.send(player, payload);
	}

	public static void sendCompanionReply(ServerPlayer player, CompanionEntity companion, String message) {
		if (!ServerPlayNetworking.canSend(player, CompanionReplyPayload.TYPE)) {
			return;
		}
		ServerPlayNetworking.send(player, new CompanionReplyPayload(companion.getName().getString(), message));
	}
}
