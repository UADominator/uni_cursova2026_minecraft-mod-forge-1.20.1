package dev.dominator.points_visualiser.tests.unit;

import dev.dominator.points_visualiser.scenarios.Steps;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;


class StepsTest {

	@Test
	void stepsRunInOrderOnePerTick() {
		List<String> log = new ArrayList<>();
		Steps steps = new Steps().then(() -> log.add("a")).then(() -> log.add("b"));

		assertFalse(steps.tick());
		assertEquals(List.of("a"), log);
		assertTrue(steps.tick());
		assertEquals(List.of("a", "b"), log);
	}

	@Test
	void waitTicksHoldsTheNextStep() {
		List<String> log = new ArrayList<>();
		Steps steps = new Steps().waitTicks(3).then(() -> log.add("after"));

		for (int i = 0; i < 4; i++) {
			steps.tick();
		}
		assertTrue(log.isEmpty());
		assertTrue(steps.tick());
		assertEquals(List.of("after"), log);
	}

	@Test
	void untilFailsOnTimeout() {
		Steps steps = new Steps().until("never", () -> false, 2);

		steps.tick();
		steps.tick();
		AssertionError failure = assertThrows(AssertionError.class, steps::tick);
		assertTrue(failure.getMessage().contains("never"));
		assertEquals(0, steps.index());
	}
}
