package com.povrax.aicompanion.client.render;

import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.world.entity.AnimationState;

/** Extra render-time state the companion model needs on top of the vanilla humanoid state. */
public class CompanionRenderState extends HumanoidRenderState {
	public final AnimationState emoteAnimationState = new AnimationState();
	public int personalityOrdinal;
	public int emoteOrdinal;
	public boolean isEmoting;
	/** True while the companion is ordered to sit (drives the seated model pose). */
	public boolean seated;
	/**
	 * Player-style auto-sneak state (narrow bridge / hazard edge) — mirrors
	 * Entity#isShiftKeyDown directly; the pose-driven isCrouching flag the
	 * base extraction fills stays independent.
	 */
	public boolean crouching;
	/** Phase 5 (spec 5A item 6): vanilla arrow count mirrored for the stuck-arrow layer. */
	public int stuckArrows;
	/** Stable per-entity seed for the stuck-arrow placement randomness. */
	public int entityId;
}
