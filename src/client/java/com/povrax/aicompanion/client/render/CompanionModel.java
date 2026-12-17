package com.povrax.aicompanion.client.render;

import java.util.EnumMap;
import java.util.Map;

import com.povrax.aicompanion.client.entity.CompanionAnimations;
import com.povrax.aicompanion.entity.CompanionEmote;

import net.minecraft.client.animation.AnimationDefinition;
import net.minecraft.client.animation.KeyframeAnimation;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.util.Mth;

/**
 * Humanoid model for the companion. It reuses the vanilla player-style box
 * mesh (identical UV layout to the 64x64 humanoid texture) and layers the
 * mod's keyframe emote animations on top of the ordinary walk/idle pose.
 */
public class CompanionModel extends HumanoidModel<CompanionRenderState> {
	private final Map<CompanionEmote, KeyframeAnimation> emoteAnimations = new EnumMap<>(CompanionEmote.class);

	public CompanionModel(ModelPart root) {
		super(root);
		for (CompanionEmote emote : CompanionEmote.values()) {
			AnimationDefinition definition = CompanionAnimations.getDefinition(emote);
			if (definition != null) {
				this.emoteAnimations.put(emote, definition.bake(root));
			}
		}
	}

	public static LayerDefinition createBodyLayer() {
		MeshDefinition mesh = HumanoidModel.createMesh(CubeDeformation.NONE, 0.0F);
		return LayerDefinition.create(mesh, 64, 64);
	}

	@Override
	public void setupAnim(CompanionRenderState state) {
		super.setupAnim(state);

		if (state.seated) {
			// Seated owns the whole pose: no crouch offsets and no idle
			// sway may bleed in. Fold the legs forward and lower every part
			// by 10 model units directly in code so the companion sits
			// firmly on the ground regardless of the emote timer — and skip
			// the SIT_DOWN keyframe here, or its position offset would
			// layer on top of the drop and sink the model.
			this.rightLeg.xRot = -((float) Math.PI / 2.0F);
			this.leftLeg.xRot = -((float) Math.PI / 2.0F);
			this.rightLeg.yRot = 0.0F;
			this.leftLeg.yRot = 0.0F;
			this.rightLeg.zRot = 0.02F;
			this.leftLeg.zRot = -0.02F;
			this.body.yRot = 0.0F;
			this.head.y += 10.0F;
			this.body.y += 10.0F;
			this.rightArm.y += 10.0F;
			this.leftArm.y += 10.0F;
			this.rightLeg.y += 10.0F;
			this.leftLeg.y += 10.0F;
			// Other emotes may still play while seated — only SIT_DOWN would
			// duplicate the position offset applied above.
			CompanionEmote emote = CompanionEmote.byOrdinal(state.emoteOrdinal);
			if (state.isEmoting && emote != CompanionEmote.SIT_DOWN) {
				KeyframeAnimation animation = this.emoteAnimations.get(emote);
				if (animation != null) {
					animation.apply(state.emoteAnimationState, state.ageInTicks, 1.0F);
				}
			}
			return;
		}

		// Player-style sneaking pose — the vanilla HumanoidModel crouch block
		// (body pitched forward, arms out, legs together, head dropped). The
		// base applies it when state.isCrouching (driven by Pose.CROUCHING);
		// this branch covers the shift-key state so the two never stack.
		if (state.crouching && !state.isCrouching) {
			this.body.xRot = 0.5F;
			this.rightArm.xRot += 0.4F;
			this.leftArm.xRot += 0.4F;
			this.rightLeg.z += 4.0F;
			this.leftLeg.z += 4.0F;
			this.head.y += 4.2F;
			this.body.y += 3.2F;
			this.leftArm.y += 3.2F;
			this.rightArm.y += 3.2F;
		}

		// Gentle procedural idle: breathing and a slight sway so it never looks frozen.
		float age = state.ageInTicks;
		float breathe = Mth.sin(age * 0.09F) * 0.025F;
		this.body.yRot += Mth.sin(age * 0.05F) * 0.03F;
		this.rightArm.zRot += breathe;
		this.leftArm.zRot -= breathe;

		// Emote animation: applied as offsets on top of the pose left by super.setupAnim.
		if (state.isEmoting) {
			KeyframeAnimation animation = this.emoteAnimations.get(CompanionEmote.byOrdinal(state.emoteOrdinal));
			if (animation != null) {
				animation.apply(state.emoteAnimationState, state.ageInTicks, 1.0F);
			}
		}
	}
}
