package com.povrax.aicompanion.registry;

import com.povrax.aicompanion.AICompanion;
import com.povrax.aicompanion.inventory.CompanionMenu;

import net.fabricmc.fabric.api.menu.v1.ExtendedMenuType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.core.Registry;

/**
 * Menu type registration (spec item 8): the companion inventory screen uses
 * an extended menu type so the entity id travels with the open-screen packet.
 */
public final class ModMenus {
	/** Extended menu type for the companion inventory GUI. */
	public static final ExtendedMenuType<CompanionMenu, CompanionMenu.Data> COMPANION_INVENTORY =
			Registry.register(
					BuiltInRegistries.MENU,
					Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "companion_inventory"),
					new ExtendedMenuType<>(CompanionMenu::new, CompanionMenu.Data.STREAM_CODEC));

	private ModMenus() {
	}

	/** Called from the main entry point; the static field performs registration. */
	public static void register() {
		// Touching the field above is the registration.
	}
}
