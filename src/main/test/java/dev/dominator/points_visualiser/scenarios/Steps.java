package dev.dominator.points_visualiser.scenarios;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;


/** Each step runs on the client thread. */
public final class Steps {

	private final List<Step> steps = new ArrayList<>();
	private int index;
	private int elapsed;


	public Steps then(Runnable action) {
		steps.add(elapsedTicks -> {
			action.run();
			return true;
		});
		return this;
	}

	public Steps waitTicks(int ticks) {
		steps.add(elapsedTicks -> elapsedTicks >= ticks);
		return this;
	}

	/** Waits until the condition holds, and fails after {@code timeoutTicks}. */
	public Steps until(String what, BooleanSupplier condition, int timeoutTicks) {
		steps.add(elapsedTicks -> {
			if (condition.getAsBoolean()) {
				return true;
			}
			if (elapsedTicks >= timeoutTicks) {
				throw new AssertionError("timed out after " + timeoutTicks + " ticks: " + what);
			}
			return false;
		});
		return this;
	}

	/** Returns true when every step is done. */
	public boolean tick() {
		if (index < steps.size() && steps.get(index).tick(elapsed++)) {
			index++;
			elapsed = 0;
		}
		return index >= steps.size();
	}

	public int index() {
		return index;
	}


	private interface Step {
		/** Returns true when the step is done. */
		boolean tick(int elapsedTicks);
	}
}
