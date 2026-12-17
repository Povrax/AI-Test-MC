package com.povrax.aicompanion.inventory;

import org.jspecify.annotations.Nullable;

import com.povrax.aicompanion.entity.CompanionEntity;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * Container menu for the companion inventory (spec item 8): 4 armor slots,
 * main-hand and off-hand, and the 27-slot backpack. The server builds it
 * directly from the companion; the client receives the entity id through
 * {@link Data} and resolves the companion locally.
 */
public class CompanionMenu extends AbstractContainerMenu {
	/** Screen-opening payload: the companion's entity id (spec item 8). */
	public record Data(int entityId) {
		public static final StreamCodec<RegistryFriendlyByteBuf, Data> STREAM_CODEC = StreamCodec.composite(
				net.minecraft.network.codec.ByteBufCodecs.VAR_INT, Data::entityId, Data::new);
	}

	/** Resolved companion (client side may briefly lag behind the spawn). */
	private final @Nullable CompanionEntity companion;
	private final int entityId;

	/** Server-side constructor: opened straight from the companion entity. */
	public CompanionMenu(int containerId, Inventory playerInventory, CompanionEntity companion) {
		this(containerId, playerInventory, companion, companion.getId());
	}

	/** Client-side constructor built from the synced opening data. */
	public CompanionMenu(int containerId, Inventory playerInventory, Data data) {
		this(containerId, playerInventory, resolve(playerInventory, data.entityId()), data.entityId());
	}

	private CompanionMenu(int containerId, Inventory playerInventory, @Nullable CompanionEntity companion, int entityId) {
		super(com.povrax.aicompanion.registry.ModMenus.COMPANION_INVENTORY, containerId);
		this.companion = companion;
		this.entityId = entityId;

		if (companion != null) {
			// Armor column (left of the backpack, right of the preview).
			this.addSlot(new Slot(companion.getInventory(), CompanionEntity.SLOT_HEAD, 84, 10, Slot.Section.EQUIPMENT));
			this.addSlot(new Slot(companion.getInventory(), CompanionEntity.SLOT_CHEST, 84, 28, Slot.Section.EQUIPMENT));
			this.addSlot(new Slot(companion.getInventory(), CompanionEntity.SLOT_LEGS, 84, 46, Slot.Section.EQUIPMENT));
			this.addSlot(new Slot(companion.getInventory(), CompanionEntity.SLOT_FEET, 84, 64, Slot.Section.EQUIPMENT));
			// Main-hand / off-hand.
			this.addSlot(new Slot(companion.getInventory(), CompanionEntity.SLOT_MAINHAND, 102, 28, Slot.Section.EQUIPMENT));
			this.addSlot(new Slot(companion.getInventory(), CompanionEntity.SLOT_OFFHAND, 102, 46, Slot.Section.EQUIPMENT));
			// 27-slot backpack (9 x 3).
			for (int row = 0; row < 3; row++) {
				for (int column = 0; column < 9; column++) {
					int slot = row * 9 + column;
					this.addSlot(new Slot(companion.getInventory(), slot,
							120 + column * 18, 10 + row * 18, Slot.Section.CONTAINER));
				}
			}
		}
	}

	private static @Nullable CompanionEntity resolve(Inventory playerInventory, int entityId) {
		if (playerInventory.player == null || playerInventory.player.level() == null) {
			return null;
		}
		return playerInventory.player.level().getEntity(entityId) instanceof CompanionEntity companion
				? companion : null;
	}

	/** The companion this menu edits, or null while the client awaits the entity. */
	public @Nullable CompanionEntity getCompanion() {
		return this.companion;
	}

	/** Entity id of the edited companion (spec item 8). */
	public int getEntityId() {
		return this.entityId;
	}

	@Override
	public ItemStack quickMoveStack(Player player, int slotIndex) {
		// No player-inventory row in this screen; shift-click is a no-op.
		return ItemStack.EMPTY;
	}

	@Override
	public boolean stillValid(Player player) {
		return this.companion != null
				&& this.companion.isAlive()
				&& this.companion.distanceToSqr(player) <= 8.0 * 8.0;
	}

	/** Display name for the screen title. */
	public Component getTitle() {
		return this.companion != null ? this.companion.getDisplayName()
				: Component.translatable("entity.aicompanion.companion");
	}
}
