package com.povrax.aicompanion.client.render;

import com.povrax.aicompanion.AICompanion;
import com.povrax.aicompanion.entity.CompanionEntity;
import com.povrax.aicompanion.entity.CompanionPullPose;

import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.ArmorModelSet;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.renderer.entity.layers.WingsLayer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.HumanoidArm;

/**
 * Renders the companion using its humanoid model and the single unified
 * {@code cheerful.png} texture (spec 3B item 1 — no per-personality
 * variants).
 *
 * <p>Equipment rendering (spec item 8): the base {@link HumanoidMobRenderer}
 * already attaches {@code ItemInHandLayer} (held weapon/tool/trident), and
 * this renderer adds the {@link HumanoidArmorLayer} so armor pieces show up
 * on the 4 armor slots.
 */
public class CompanionRenderer extends HumanoidMobRenderer<CompanionEntity, CompanionRenderState, CompanionModel> {
	private static final Identifier[] TEXTURES = new Identifier[] {
			texture("cheerful")
	};

	public CompanionRenderer(EntityRendererProvider.Context context) {
		super(context, new CompanionModel(context.bakeLayer(CompanionRenderLayer.MAIN)), 0.4F);
		// Spec item 8 + 4A item 1: player-style armor layer whose armor
		// models are CompanionModel instances too, so setupAnim applies the
		// identical seated/crouch/emote transforms to body and armor —
		// pieces stay locked instead of floating above the seated body.
		addLayer(new HumanoidArmorLayer<>(this,
				ArmorModelSet.bake(ModelLayers.PLAYER_ARMOR, context.getModelSet(), CompanionModel::new),
				context.getEquipmentRenderer()));
		// Round-3 spec item 2: the base HumanoidMobRenderer already
		// attaches the vanilla WingsLayer (elytra), which renders from the
		// untouched entity origin and leaves a worn Elytra floating above
		// the seated back. Swap it for the companion's own copy that drops
		// with the seated pose (remove first — ours is a WingsLayer too).
		this.layers.removeIf(layer -> layer instanceof WingsLayer<?, ?>);
		addLayer(new CompanionWingsLayer(this, context.getModelSet(), context.getEquipmentRenderer()));
		// Phase 5 (spec 5A item 6): arrows that struck the companion stay
		// visibly embedded — the vanilla StuckInBodyLayer is bound to the
		// Avatar/Player render state, so this custom layer retypes it for
		// the companion model.
		addLayer(new CompanionArrowLayer(this, context));
	}

	private static Identifier texture(String name) {
		return Identifier.fromNamespaceAndPath(AICompanion.MOD_ID, "textures/entity/companion/" + name + ".png");
	}

	@Override
	public CompanionRenderState createRenderState() {
		return new CompanionRenderState();
	}

	@Override
	public void extractRenderState(CompanionEntity entity, CompanionRenderState state, float partialTicks) {
		super.extractRenderState(entity, state, partialTicks);
		state.emoteAnimationState.copyFrom(entity.emoteAnimationState);
		state.personalityOrdinal = entity.getPersonality().ordinal();
		state.emoteOrdinal = entity.getEmote().ordinal();
		state.isEmoting = entity.isEmoting();
		state.seated = entity.isSeated();
		state.crouching = entity.isShiftKeyDown();
		// Phase 5 (spec 5A item 6): arrow count + a stable placement seed.
		state.stuckArrows = entity.getArrowCount();
		state.entityId = entity.getId();
		this.extractArmPoses(entity, state);
	}

	/**
	 * Phase 6 polish (spec 1.21.4 item 8): third-person pull poses.
	 * {@code BOW_AND_ARROW} while the bow draws, {@code CROSSBOW_CHARGE}
	 * while the crossbow charges and {@code CROSSBOW_HOLD} once it is
	 * loaded (or simply carried loaded) — without these the arms stay in
	 * the empty pose through the whole draw and the pull reads as a bug.
	 */
	private void extractArmPoses(CompanionEntity entity, CompanionRenderState state) {
		CompanionPullPose pose = CompanionPullPose.of(entity.isUsingItem(),
				entity.getUseItem(), entity.getMainHandItem());
		switch (pose) {
			case BOW -> setMainArmPose(state, HumanoidModel.ArmPose.BOW_AND_ARROW);
			case CROSSBOW_CHARGE -> setMainArmPose(state, HumanoidModel.ArmPose.CROSSBOW_CHARGE);
			case CROSSBOW_HOLD -> setMainArmPose(state, HumanoidModel.ArmPose.CROSSBOW_HOLD);
			default -> {
			}
		}
	}

	/** Mirrors the pull pose onto whichever arm actually holds the weapon. */
	private static void setMainArmPose(CompanionRenderState state, HumanoidModel.ArmPose pose) {
		if (state.mainArm == HumanoidArm.LEFT) {
			state.leftArmPose = pose;
		} else {
			state.rightArmPose = pose;
		}
	}

	@Override
	public Identifier getTextureLocation(CompanionRenderState state) {
		int index = state.personalityOrdinal;
		if (index < 0 || index >= TEXTURES.length) {
			index = 0;
		}
		return TEXTURES[index];
	}
}
