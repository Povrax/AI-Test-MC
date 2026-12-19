package com.povrax.aicompanion.client.render;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer;
import net.minecraft.client.renderer.entity.layers.WingsLayer;

/**
 * Round-3 spec item 2: the companion's wings (elytra) layer with the
 * seated fix.
 *
 * <p>{@link CompanionModel#setupAnim} drops every body part by
 * {@code SEATED_DROP = 11.8F} (0.7375 blocks) when the companion sits,
 * but the vanilla {@link WingsLayer} renders from the untouched entity
 * origin — so a worn Elytra floated in mid-air above the seated back.
 * This layer keeps the vanilla wing rendering and translates the whole
 * wing model down by the identical {@code 11.8 / 16 = 0.7375} blocks
 * while seated, so the wings sit flush on the seated back.
 */
public class CompanionWingsLayer extends WingsLayer<CompanionRenderState, CompanionModel> {
	/** Round-3 spec item 2: 11.8 model units = 0.7375 blocks of drop. */
	public static final float SEATED_DROP_BLOCKS = 11.8F / 16.0F;

	public CompanionWingsLayer(RenderLayerParent<CompanionRenderState, CompanionModel> parent,
			EntityModelSet modelSet, EquipmentLayerRenderer equipmentRenderer) {
		super(parent, modelSet, equipmentRenderer);
	}

	@Override
	public void submit(PoseStack poseStack, SubmitNodeCollector submitNodeCollector, int lightCoords,
			CompanionRenderState state, float yRot, float xRot) {
		if (!state.seated) {
			super.submit(poseStack, submitNodeCollector, lightCoords, state, yRot, xRot);
			return;
		}
		// Model space pushes parts downward (+y); the render PoseStack grows
		// upward, so the seated drop is a NEGATIVE y translation of the
		// same 11.8 / 16 magnitude the body parts received.
		poseStack.pushPose();
		poseStack.translate(0.0F, -SEATED_DROP_BLOCKS, 0.0F);
		super.submit(poseStack, submitNodeCollector, lightCoords, state, yRot, xRot);
		poseStack.popPose();
	}
}
