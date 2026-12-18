package com.povrax.aicompanion.ai.locomotion;

import java.util.List;

import net.minecraft.core.BlockPos;

/**
 * Mutable execution state of one planned parkour route: the goal it was built
 * for, the remaining steps and the watchdog timestamps used by
 * {@link ParkourDriver}.
 */
public final class ParkourRoute {
	private final BlockPos goal;
	private final List<ParkourPlanner.Step> steps;
	private int index;
	private int lastAdvanceTick;
	private int lastMoveTick;

	public ParkourRoute(BlockPos goal, List<ParkourPlanner.Step> steps, int createdTick) {
		this.goal = goal;
		this.steps = steps;
		this.index = 0;
		this.lastAdvanceTick = createdTick;
		this.lastMoveTick = Integer.MIN_VALUE / 2;
	}

	public BlockPos getGoal() {
		return this.goal;
	}

	public ParkourPlanner.Step current() {
		return this.steps.get(this.index);
	}

	public int getIndex() {
		return this.index;
	}

	public int size() {
		return this.steps.size();
	}

	public boolean isDone() {
		return this.index >= this.steps.size();
	}

	public int getLastAdvanceTick() {
		return this.lastAdvanceTick;
	}

	public void advance(int tick) {
		this.index++;
		this.lastAdvanceTick = tick;
	}

	public boolean moveDue(int tick) {
		return tick - this.lastMoveTick >= 5;
	}

	public void markMoved(int tick) {
		this.lastMoveTick = tick;
	}
}
