package dev.dominator.points_visualiser.scenarios;


/**
 * In-game script for {@code runTest}. Runs only when its name is in {@code -Pscenarios}. Register
 * every implementation in {@link Scenarios}.
 *
 * <p>{@link #build} runs once the player is in a world, then the steps play one per client tick.
 * A step that throws ends the scenario with FAIL. Result: {@code run/scenario-results/<name>.txt}.
 */
public interface Scenario {

	void build(Steps steps, ScenarioContext ctx);
}
