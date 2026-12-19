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

	/**
	 * Phase 5 (spec 5A item 6): body parts the stuck-arrow layer picks
	 * placements from (vanilla {@code PlayerModel.getRandomBodyPart}
	 * equivalent — the HumanoidModel parts are protected).
	 */
	public ModelPart[] stuckBodyParts() {
		return new ModelPart[] {this.head, this.body,
				this.rightArm, this.leftArm, this.rightLeg, this.leftLeg};
	}

	public static LayerDefinition createBodyLayer() {
		MeshDefinition mesh = HumanoidModel.createMesh(CubeDeformation.NONE, 0.0F);
		return LayerDefinition.create(mesh, 64, 64);
	}

	/**
	 * Phase 6 polish (spec 1.21.4 item 2): how far the seated pose drops
	 * every model part. The old 10.0F lift left the companion visibly
	 * hovering above the chair — 11.8F plants head, body, arms and legs
	 * flush with the seat.
	 */
	public static final float SEATED_DROP = 11.8F;

	@Override
	public void setupAnim(CompanionRenderState state) {
		super.setupAnim(state);

		if (state.seated) {
			// Seated owns the whole pose: no crouch offsets and no idle
			// sway may bleed in. The leg/arm pivots mirror vanilla
			// HumanoidModel's riding block (spec 4A item 1) and every part
			// drops by 10 model units so the companion sits firmly on the
			// ground regardless of the emote timer. The armor layer bakes
			// the SAME CompanionModel (see CompanionRenderer), so helmets,
			// chestplates, leggings and boots stay locked onto the body
			// through sitting, crouching and every emote — and the SIT_DOWN
			// keyframe stays skipped here, or its position offset would
			// layer on top of the drop and sink the model.
			this.rightLeg.xRot = -1.4137167F;
			this.leftLeg.xRot = -1.4137167F;
			this.rightLeg.yRot = 0.31415927F;
			this.leftLeg.yRot = -0.31415927F;
			this.rightLeg.zRot = 0.07853982F;
			this.leftLeg.zRot = -0.07853982F;
			this.rightArm.xRot -= 0.62831855F;
			this.leftArm.xRot -= 0.62831855F;
			this.body.yRot = 0.0F;
			this.head.y += SEATED_DROP;
			this.body.y += SEATED_DROP;
			this.rightArm.y += SEATED_DROP;
			this.leftArm.y += SEATED_DROP;
			this.rightLeg.y += SEATED_DROP;
			this.leftLeg.y += SEATED_DROP;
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
		// Round-3 spec item 2: skipped in glide — the vanilla fall-flying
		// pose (horizontal body, full wing/arm spread) must survive intact,
		// so no idle sway may bend it while the companion is airborne.
		if (!state.isFallFlying) {
			float age = state.ageInTicks;
			float breathe = Mth.sin(age * 0.09F) * 0.025F;
			this.body.yRot += Mth.sin(age * 0.05F) * 0.03F;
			this.rightArm.zRot += breathe;
			this.leftArm.zRot -= breathe;
		}

		// Emote animation: applied as offsets on top of the pose left by super.setupAnim.
		if (state.isEmoting) {
			KeyframeAnimation animation = this.emoteAnimations.get(CompanionEmote.byOrdinal(state.emoteOrdinal));
			if (animation != null) {
				animation.apply(state.emoteAnimationState, state.ageInTicks, 1.0F);
			}
		}
	}
}
