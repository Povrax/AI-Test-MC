package com.povrax.aicompanion.network;

import com.povrax.aicompanion.AICompanion;
import com.povrax.aicompanion.ai.CompanionBrain;
import com.povrax.aicompanion.ai.debug.CompanionDebugSessions;
import com.povrax.aicompanion.ai.debug.CompanionDebugTracker;
import com.povrax.aicompanion.entity.CompanionEntity;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * Small payload set that lets the client-side voice assistant talk to the
 * server-side brain, lets the server push companion status back to the HUD and
 * streams the F8 debug telemetry.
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

	/**
	 * Client → server: toggles the companion's follow/stay order from the
	 * GUI button (spec 4A item 2 + Phase 6 spec 6 item 1). The server
	 * verifies ownership before flipping the FOLLOW/STAY movement stance.
	 */
	public record ToggleFollowPayload(int entityId) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<ToggleFollowPayload> TYPE = new CustomPacketPayload.Type<>(
				Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "toggle_follow"));
		public static final StreamCodec<RegistryFriendlyByteBuf, ToggleFollowPayload> CODEC = StreamCodec.composite(
				net.minecraft.network.codec.ByteBufCodecs.VAR_INT, ToggleFollowPayload::entityId,
				ToggleFollowPayload::new);

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/**
	 * Client → server: flips the synced combat stance between AGGRESSIVE
	 * and PASSIVE (spec 5A item 4). The server verifies ownership before
	 * touching the companion.
	 */
	public record ToggleCombatModePayload(int entityId) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<ToggleCombatModePayload> TYPE = new CustomPacketPayload.Type<>(				Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "toggle_combat_mode"));
		public static final StreamCodec<RegistryFriendlyByteBuf, ToggleCombatModePayload> CODEC = StreamCodec.composite(
				net.minecraft.network.codec.ByteBufCodecs.VAR_INT, ToggleCombatModePayload::entityId,
				ToggleCombatModePayload::new);

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/**
	 * Client → server: flips one of the Phase 6 GUI settings —
	 * {@code CompanionEntity.SETTING_PICKUP} or
	 * {@code CompanionEntity.SETTING_AUTO_EQUIP} (spec 6 item 2). The
	 * server verifies ownership, then the new state travels back to every
	 * client through the synced entity data.
	 */
	public record ToggleSettingPayload(int entityId, int setting) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<ToggleSettingPayload> TYPE = new CustomPacketPayload.Type<>(
				Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "toggle_setting"));
		public static final StreamCodec<RegistryFriendlyByteBuf, ToggleSettingPayload> CODEC = StreamCodec.of(
				(buf, payload) -> {
					buf.writeVarInt(payload.entityId());
					buf.writeVarInt(payload.setting());
				},
				buf -> new ToggleSettingPayload(buf.readVarInt(), buf.readVarInt()));

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/** Server → client: one companion's state so the HUD can show it (incl. hunger/armor, spec item 9). */
	public record CompanionStatePayload(int entityId, String name, int personality, int emote, float health,
			int distance, int foodLevel, int armor) implements CustomPacketPayload {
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
					buf.writeVarInt(payload.foodLevel());
					buf.writeVarInt(payload.armor());
				},
				buf -> new CompanionStatePayload(buf.readVarInt(), buf.readUtf(256), buf.readVarInt(),
						buf.readVarInt(), buf.readFloat(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt()));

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

	/** Client → server: toggles the F8 debug telemetry stream for the sending player. */
	public record DebugTogglePayload(boolean enabled) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<DebugTogglePayload> TYPE = new CustomPacketPayload.Type<>(
				Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "debug_toggle"));
		public static final StreamCodec<RegistryFriendlyByteBuf, DebugTogglePayload> CODEC = StreamCodec.of(
				(buf, payload) -> buf.writeBoolean(payload.enabled()),
				buf -> new DebugTogglePayload(buf.readBoolean()));

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	/**
	 * Server → client: one debug sample for the F8 overlay — active goal, target,
	 * speed mode, hazard score, health, the last decision lines and the last error.
	 */
	public record CompanionDebugPayload(int entityId, String goal, float targetX, float targetY, float targetZ,
			String speedMode, float hazardScore, float health, String decisions, String lastError) implements CustomPacketPayload {
		public static final CustomPacketPayload.Type<CompanionDebugPayload> TYPE = new CustomPacketPayload.Type<>(
				Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "companion_debug"));
		public static final StreamCodec<RegistryFriendlyByteBuf, CompanionDebugPayload> CODEC = StreamCodec.of(
				(buf, payload) -> {
					buf.writeVarInt(payload.entityId());
					buf.writeUtf(payload.goal(), 512);
					buf.writeFloat(payload.targetX());
					buf.writeFloat(payload.targetY());
					buf.writeFloat(payload.targetZ());
					buf.writeUtf(payload.speedMode(), 32);
					buf.writeFloat(payload.hazardScore());
					buf.writeFloat(payload.health());
					buf.writeUtf(payload.decisions(), 4096);
					buf.writeUtf(payload.lastError(), 1024);
				},
				buf -> new CompanionDebugPayload(buf.readVarInt(), buf.readUtf(512),
						buf.readFloat(), buf.readFloat(), buf.readFloat(),
						buf.readUtf(32), buf.readFloat(), buf.readFloat(),
						buf.readUtf(4096), buf.readUtf(1024)));

		@Override
		public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}
	}

	public static void registerPayloadTypes() {
		PayloadTypeRegistry.serverboundPlay().register(SpeechPayload.TYPE, SpeechPayload.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(DebugTogglePayload.TYPE, DebugTogglePayload.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(ToggleFollowPayload.TYPE, ToggleFollowPayload.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(ToggleCombatModePayload.TYPE, ToggleCombatModePayload.CODEC);
		PayloadTypeRegistry.serverboundPlay().register(ToggleSettingPayload.TYPE, ToggleSettingPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(CompanionStatePayload.TYPE, CompanionStatePayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(CompanionReplyPayload.TYPE, CompanionReplyPayload.CODEC);
		PayloadTypeRegistry.clientboundPlay().register(CompanionDebugPayload.TYPE, CompanionDebugPayload.CODEC);
	}

	public static void registerServerReceivers() {
		ServerPlayNetworking.registerGlobalReceiver(SpeechPayload.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			if (player == null) {
				return;
			}
			context.server().execute(() -> CompanionBrain.get().handleSpeech(player, payload.text(), payload.spoken()));
		});

		ServerPlayNetworking.registerGlobalReceiver(DebugTogglePayload.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			if (player == null) {
				return;
			}
			context.server().execute(() -> CompanionDebugSessions.get().set(player, payload.enabled()));
		});

		ServerPlayNetworking.registerGlobalReceiver(ToggleFollowPayload.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			if (player == null) {
				return;
			}
			context.server().execute(() -> handleToggleFollow(player, payload.entityId()));
		});

		ServerPlayNetworking.registerGlobalReceiver(ToggleCombatModePayload.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			if (player == null) {
				return;
			}
			context.server().execute(() -> handleToggleCombatMode(player, payload.entityId()));
		});

		ServerPlayNetworking.registerGlobalReceiver(ToggleSettingPayload.TYPE, (payload, context) -> {
			ServerPlayer player = context.player();
			if (player == null) {
				return;
			}
			context.server().execute(() -> handleToggleSetting(player, payload.entityId(), payload.setting()));
		});

		ServerPlayConnectionEvents.DISCONNECT.register((listener, server) ->
				CompanionDebugSessions.get().remove(listener.player.getUUID()));
	}

	/**
	 * Applies the GUI follow/stay toggle (spec 4A item 2 + Phase 6 spec 6
	 * item 1): only the owner's UUID may flip the movement stance, so a
	 * stray packet from any other player is ignored.
	 *
	 * <p>Phase 6 changed the button's meaning from "sit/stand" to the
	 * explicit FOLLOW &harr; STAY stance. Switching back to FOLLOW while
	 * seated stands the companion up ({@link CompanionEntity#setStance}),
	 * which is exactly the "un-sitting switches back to FOLLOW" rule.
	 */
	public static void handleToggleFollow(Player player, int entityId) {
		if (!(player.level().getEntity(entityId) instanceof CompanionEntity companion)) {
			return;
		}
		EntityReference<LivingEntity> owner = companion.getOwnerReference();
		if (owner == null || !owner.getUUID().equals(player.getUUID())) {
			return;
		}
		// Round-3 spec item 1: one button cycles all three explicit
		// stances SIT -> FOLLOW -> STAY -> SIT on the server.
		companion.setStance(CompanionEntity.nextStance(companion.getStance()));
	}

	/**
	 * Applies the GUI combat-stance toggle (spec 5A item 4 + Phase 6 spec
	 * 6 item 1): only the owner may move {@code DATA_COMBAT_MODE}, cycling
	 * PASSIVE &rarr; NEUTRAL &rarr; AGGRESSIVE &rarr; PASSIVE on the
	 * server so the client can never desync the order. Entering PASSIVE
	 * drops the current target immediately ({@code setCombatMode}).
	 */
	public static void handleToggleCombatMode(Player player, int entityId) {
		if (!(player.level().getEntity(entityId) instanceof CompanionEntity companion)) {
			return;
		}
		EntityReference<LivingEntity> owner = companion.getOwnerReference();
		if (owner == null || !owner.getUUID().equals(player.getUUID())) {
			return;
		}
		companion.setCombatMode(companion.nextCombatMode());
	}

	/**
	 * Applies a GUI PICKUP / AUTO-EQUIP toggle (Phase 6 spec 6 item 2):
	 * owner-gated like every other companion control. The new state rides
	 * back to the client through the synced entity data, so the button
	 * label updates without closing the screen.
	 */
	public static void handleToggleSetting(Player player, int entityId, int setting) {
		if (!(player.level().getEntity(entityId) instanceof CompanionEntity companion)) {
			return;
		}
		EntityReference<LivingEntity> owner = companion.getOwnerReference();
		if (owner == null || !owner.getUUID().equals(player.getUUID())) {
			return;
		}
		companion.toggleSetting(setting);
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
				Math.round(player.distanceTo(companion)),
				companion.getFoodLevel(),
				companion.getArmorValue());
		ServerPlayNetworking.send(player, payload);
	}

	public static void sendCompanionReply(ServerPlayer player, CompanionEntity companion, String message) {
		if (!ServerPlayNetworking.canSend(player, CompanionReplyPayload.TYPE)) {
			return;
		}
		ServerPlayNetworking.send(player, new CompanionReplyPayload(companion.getName().getString(), message));
	}

	/** Pushes one debug sample for the given companion to a subscribed player. */
	public static void sendCompanionDebug(ServerPlayer player, CompanionEntity companion) {
		if (!ServerPlayNetworking.canSend(player, CompanionDebugPayload.TYPE)) {
			return;
		}
		CompanionDebugTracker tracker = companion.getDebugTracker();
		ServerPlayNetworking.send(player, new CompanionDebugPayload(
				companion.getId(),
				tracker.getActiveGoal(),
				(float) tracker.getTargetX(),
				(float) tracker.getTargetY(),
				(float) tracker.getTargetZ(),
				tracker.getSpeedMode(),
				tracker.getHazardScore(),
				companion.getHealth(),
				tracker.tailText(10),
				tracker.getLastError()));
	}

	/** Pushes an "no companion nearby" placeholder sample to a subscribed player. */
	public static void sendCompanionDebugAbsent(ServerPlayer player) {
		if (!ServerPlayNetworking.canSend(player, CompanionDebugPayload.TYPE)) {
			return;
		}
		float nan = Float.NaN;
		ServerPlayNetworking.send(player, new CompanionDebugPayload(
				-1, "no_companion", nan, nan, nan, "idle", 0.0F, 0.0F, "", ""));
	}
}
