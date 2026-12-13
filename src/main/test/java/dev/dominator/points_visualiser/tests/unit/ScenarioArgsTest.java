package dev.dominator.points_visualiser.tests.unit;

import dev.dominator.points_visualiser.scenarios.Scenario;
import dev.dominator.points_visualiser.scenarios.ScenarioRunner;
import dev.dominator.points_visualiser.scenarios.ScenarioRunner.Selected;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;


class ScenarioArgsTest {

	private static final Scenario NOOP = (steps, ctx) -> { };
	private static final Map<String, Scenario> KNOWN = Map.of("a", NOOP, "b", NOOP);


	@Test
	void noPropertySelectsNothing() {
		assertTrue(ScenarioRunner.parse("", KNOWN).isEmpty());
	}

	@Test
	void namesKeepOrderAndCarryTheirArgs() {
		List<Selected> selected = ScenarioRunner.parse("b:1:x, a", KNOWN);

		assertEquals(List.of("b", "a"), selected.stream().map(Selected::name).toList());
		assertEquals(List.of("1", "x"), selected.get(0).args());
		assertEquals(List.of(), selected.get(1).args());
	}

	@Test
	void unknownNameFailsAndListsTheKnownOnes() {
		IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
			() -> ScenarioRunner.parse("a,typo", KNOWN));

		assertTrue(failure.getMessage().contains("typo") && failure.getMessage().contains("[a, b]"));
	}
}
