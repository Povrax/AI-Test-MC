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
 * Container menu for the companion inventory (spec item 8 + 3B item 3):
 * the companion's 33 slots (4 armor, main-hand, off-hand, 27-slot
 * backpack) AND the player's 36 inventory slots (9 x 3 + hotbar), wired
 * together with shift-click transfer ({@link #quickMoveStack}). The server
 * builds it directly from the companion; the client receives the entity id
 * through {@link Data} and resolves the companion locally.
 */
public class CompanionMenu extends AbstractContainerMenu {
	/** Equipment slots at menu indices 0..5 (armor x4 + hands x2). */
	public static final int EQUIPMENT_SLOT_COUNT = 6;
	/** Backpack slots at menu indices 6..32 (9 x 3). */
	public static final int BACKPACK_SLOT_COUNT = 27;
	/** All companion slots (menu indices 0..32); player slots follow. */
	public static final int COMPANION_SLOT_COUNT = EQUIPMENT_SLOT_COUNT + BACKPACK_SLOT_COUNT;
	/** First player main-inventory slot index (after the companion slots). */
	private static final int PLAYER_MAIN_START = COMPANION_SLOT_COUNT;
	/** Top of the player 9 x 3 grid inside the screen (spec 3B item 3). */
	private static final int PLAYER_INVENTORY_TOP = 150;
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

		// The player's own 36 inventory slots (9 x 3 + hotbar) — spec 3B
		// item 3: bound after the companion slots so shift-click can move
		// items both ways. addStandardInventorySlots appends the 27 main
		// slots first and the 9 hotbar slots at top + 58.
		this.addStandardInventorySlots(playerInventory, 8, PLAYER_INVENTORY_TOP);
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
		if (this.companion == null) {
			return ItemStack.EMPTY;
		}
		// ChestMenu-style two-way transfer (spec 3B item 3): companion
		// slots (0..32) push into the player inventory (main, then
		// hotbar); player slots push into the backpack first, then the
		// equipment slots.
		ItemStack clicked = ItemStack.EMPTY;
		Slot slot = this.slots.get(slotIndex);
		if (slot != null && slot.hasItem()) {
			ItemStack stack = slot.getItem();
			clicked = stack.copy();
			if (slotIndex < COMPANION_SLOT_COUNT) {
				if (!this.moveItemStackTo(stack, PLAYER_MAIN_START, PLAYER_MAIN_START + 27, true)
						&& !this.moveItemStackTo(stack, PLAYER_MAIN_START + 27, this.slots.size(), true)) {
					return ItemStack.EMPTY;
				}
			} else if (!this.moveItemStackTo(stack, EQUIPMENT_SLOT_COUNT, COMPANION_SLOT_COUNT, false)
					&& !this.moveItemStackTo(stack, 0, EQUIPMENT_SLOT_COUNT, false)) {
				return ItemStack.EMPTY;
			}
			if (stack.isEmpty()) {
				slot.setByPlayer(ItemStack.EMPTY);
			} else {
				slot.setChanged();
			}
		}
		return clicked;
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
