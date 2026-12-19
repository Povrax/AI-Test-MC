package com.povrax.aicompanion.inventory;

import org.jspecify.annotations.Nullable;

import com.povrax.aicompanion.entity.CompanionEntity;

import net.minecraft.core.component.DataComponents;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.item.equipment.Equippable;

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
	/** Phase 6 (spec 6 items 1-2): player grid top — two extra button
	 *  rows pushed it down; hotbar lands at y=208 inside the 234 panel. */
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
			// Armor column (left of the backpack, right of the preview) —
			// spec 4A item 2: strict EquipmentSlot filters, only matching
			// armor may be placed (helmet → HEAD, chestplate → CHEST, ...).
			this.addSlot(new ArmorSlot(companion.getInventory(), CompanionEntity.SLOT_HEAD, 84, 10,
					EquipmentSlot.HEAD, Slot.Section.EQUIPMENT));
			this.addSlot(new ArmorSlot(companion.getInventory(), CompanionEntity.SLOT_CHEST, 84, 28,
					EquipmentSlot.CHEST, Slot.Section.EQUIPMENT));
			this.addSlot(new ArmorSlot(companion.getInventory(), CompanionEntity.SLOT_LEGS, 84, 46,
					EquipmentSlot.LEGS, Slot.Section.EQUIPMENT));
			this.addSlot(new ArmorSlot(companion.getInventory(), CompanionEntity.SLOT_FEET, 84, 64,
					EquipmentSlot.FEET, Slot.Section.EQUIPMENT));
			// Main-hand / off-hand.
			this.addSlot(new Slot(companion.getInventory(), CompanionEntity.SLOT_MAINHAND, 102, 28, Slot.Section.EQUIPMENT));
			this.addSlot(new Slot(companion.getInventory(), CompanionEntity.SLOT_OFFHAND, 102, 46, Slot.Section.EQUIPMENT));
			// 27-slot backpack (9 x 3).
			for (int row = 0; row < 3; row++) {
				for (int column = 0; column < 9; column++) {
					int slot = row * 9 + column;
					this.addSlot(new Slot(companion.getInventory(), slot,
							120 + column * 18, 14 + row * 18, Slot.Section.CONTAINER));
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
		// ChestMenu-style two-way transfer (spec 3B item 3 + 4A item 2):
		// companion slots (0..32) push into the player inventory (main,
		// then hotbar); player slots push armor straight into its matching
		// armor slot, everything else into the backpack first and only then
		// the hand slots — armor-slot routing never bypasses mayPlace.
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
			} else {
				EquipmentSlot armor = armorSlotOf(stack);
				boolean moved;
				if (stack.getItem() instanceof ShieldItem || stack.is(Items.TOTEM_OF_UNDYING)) {
					// Round-3 spec item 7: shields and totems route straight
					// to the off-hand (equipment ordinal 5 = menu index 32)
					// — never into the backpack as filler.
					int offhand = COMPANION_SLOT_COUNT - 1;
					moved = this.moveItemStackTo(stack, offhand, offhand + 1, false)
							|| this.moveItemStackTo(stack, EQUIPMENT_SLOT_COUNT, COMPANION_SLOT_COUNT, false);
				} else if (armor != null) {
					int armorIndex = armorMenuIndex(armor);
					moved = this.moveItemStackTo(stack, armorIndex, armorIndex + 1, false)
							|| this.moveItemStackTo(stack, EQUIPMENT_SLOT_COUNT, COMPANION_SLOT_COUNT, false);
				} else {
					moved = this.moveItemStackTo(stack, EQUIPMENT_SLOT_COUNT, COMPANION_SLOT_COUNT, false)
							|| this.moveItemStackTo(stack, EQUIPMENT_SLOT_COUNT - 2, EQUIPMENT_SLOT_COUNT, false);
				}
				if (!moved) {
					return ItemStack.EMPTY;
				}
			}
			if (stack.isEmpty()) {
				slot.setByPlayer(ItemStack.EMPTY);
			} else {
				slot.setChanged();
			}
		}
		return clicked;
	}

	/**
	 * The armor slot (menu index 0..3) an item belongs in, or null when the
	 * item is not armor for the HEAD/CHEST/LEGS/FEET slots (spec 4A item 2).
	 */
	private static @Nullable EquipmentSlot armorSlotOf(ItemStack stack) {
		Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
		if (equippable == null) {
			return null;
		}
		return switch (equippable.slot()) {
			case HEAD, CHEST, LEGS, FEET -> equippable.slot();
			default -> null;
		};
	}

	/** Menu index of an armor slot: the four armor slots are added first (0..3). */
	private static int armorMenuIndex(EquipmentSlot slot) {
		return switch (slot) {
			case HEAD -> 0;
			case CHEST -> 1;
			case LEGS -> 2;
			case FEET -> 3;
			default -> -1;
		};
	}

	/**
	 * A slot that only accepts the matching {@link EquipmentSlot} armor
	 * piece (spec 4A item 2): rotten flesh, blocks, weapons and mismatched
	 * armor pieces are all rejected by {@link #mayPlace(ItemStack)}.
	 */
	private static final class ArmorSlot extends Slot {
		private final EquipmentSlot expected;

		ArmorSlot(net.minecraft.world.Container container, int index, int x, int y, EquipmentSlot expected,
				Section section) {
			super(container, index, x, y, section);
			this.expected = expected;
		}

		@Override
		public boolean mayPlace(ItemStack stack) {
			Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
			return equippable != null && equippable.slot() == this.expected;
		}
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
