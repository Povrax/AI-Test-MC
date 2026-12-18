package com.povrax.aicompanion.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;

import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.object.projectile.ArrowModel;
import net.minecraft.client.renderer.OverlayTexture;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.RenderLayer;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.state.ArrowRenderState;
import net.minecraft.client.renderer.entity.TippableArrowRenderer;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;

/**
 * Phase 5 (spec 5A item 6): renders the arrows stuck in the companion's
 * body. Vanilla {@code StuckInBodyLayer} is bound to
 * {@code RenderLayer<AvatarRenderState, PlayerModel>} (its random body
 * part comes from {@code PlayerModel.getRandomBodyPart}), so it cannot be
 * attached to the companion renderer — this layer retypes the exact same
 * embedded-arrow logic for {@link CompanionRenderState} /
 * {@link CompanionModel}.
 *
 * <p>Arrow count is vanilla-synced: {@code AbstractArrow.onHitEntity}
 * increments {@code setArrowCount} on every LivingEntity it strikes (no
 * pierce left), {@code LivingEntity.tick} counts it back down — the
 * companion only mirrors the value into its render state.
 */
public class CompanionArrowLayer extends RenderLayer<CompanionRenderState, CompanionModel> {
	private static final Identifier TEXTURE = TippableArrowRenderer.NORMAL_ARROW_LOCATION;

	private final ArrowModel arrowModel;
	private final ArrowRenderState arrowState = new ArrowRenderState();

	public CompanionArrowLayer(RenderLayerParent<CompanionRenderState, CompanionModel> renderer,
			net.minecraft.client.renderer.entity.EntityRendererProvider.Context context) {
		super(renderer);
		this.arrowModel = new ArrowModel(context.bakeLayer(ModelLayers.ARROW));
	}

	@Override
	public void submit(PoseStack poseStack, SubmitNodeCollector submitNodeCollector, int lightCoords,
			CompanionRenderState state, float yRot, float xRot) {
		int count = state.stuckArrows;
		if (count <= 0 || state.isInvisible) {
			return;
		}
		// Seed from the entity id: placements stay stable across frames
		// (no per-frame jitter) and differ between companions.
		RandomSource random = RandomSource.create((long) state.entityId);
		for (int i = 0; i < count; i++) {
			poseStack.pushPose();
			ModelPart[] parts = getParentModel().stuckBodyParts();
			ModelPart modelPart = parts[random.nextInt(parts.length)];
			ModelPart.Cube cube = modelPart.getRandomCube(random);
			modelPart.translateAndRotate(poseStack);
			float midX = random.nextFloat();
			float midY = random.nextFloat();
			float midZ = random.nextFloat();
			poseStack.translate(
					Mth.lerp(midX, cube.minX, cube.maxX) / 16.0F,
					Mth.lerp(midY, cube.minY, cube.maxY) / 16.0F,
					Mth.lerp(midZ, cube.minZ, cube.maxZ) / 16.0F);
			submitStuckArrow(poseStack, submitNodeCollector, lightCoords,
					-midX * 2.0F + 1.0F, -midY * 2.0F + 1.0F, -midZ * 2.0F + 1.0F,
					state.outlineColor);
			poseStack.popPose();
		}
	}

	/** Orients and submits one arrow model along the embedded direction. */
	private void submitStuckArrow(PoseStack poseStack, SubmitNodeCollector collector, int lightCoords,
			float dirX, float dirY, float dirZ, int outlineColor) {
		float horizontal = Mth.sqrt(dirX * dirX + dirZ * dirZ);
		float yRot = (float) (Math.atan2(dirX, dirZ) * (180.0D / Math.PI));
		float xRot = (float) (Math.atan2(dirY, horizontal) * (180.0D / Math.PI));
		poseStack.mulPose(Axis.YP.rotationDegrees(yRot - 90.0F));
		poseStack.mulPose(Axis.ZP.rotationDegrees(xRot));
		collector.submitModel(this.arrowModel, this.arrowState, poseStack,
				TEXTURE, lightCoords, OverlayTexture.NO_OVERLAY, outlineColor);
	}
}
