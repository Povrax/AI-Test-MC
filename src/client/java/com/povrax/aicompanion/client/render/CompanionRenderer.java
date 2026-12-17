package com.povrax.aicompanion.client.render;

import com.povrax.aicompanion.AICompanion;
import com.povrax.aicompanion.entity.CompanionEntity;

import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.resources.Identifier;

/** Renders the companion using its humanoid model and per-personality texture. */
public class CompanionRenderer extends HumanoidMobRenderer<CompanionEntity, CompanionRenderState, CompanionModel> {
	private static final Identifier[] TEXTURES = new Identifier[] {
			texture("cheerful"),
			texture("grumpy"),
			texture("calm"),
			texture("plucky")
	};

	public CompanionRenderer(EntityRendererProvider.Context context) {
		super(context, new CompanionModel(context.bakeLayer(CompanionRenderLayer.MAIN)), 0.4F);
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
