package com.povrax.aicompanion.client.render;

import com.povrax.aicompanion.AICompanion;

import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.resources.Identifier;

public final class CompanionRenderLayer {
	private CompanionRenderLayer() {
	}

	public static final ModelLayerLocation MAIN = new ModelLayerLocation(
			Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "companion"), "main");
}
