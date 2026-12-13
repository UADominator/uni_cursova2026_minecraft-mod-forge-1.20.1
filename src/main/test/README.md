# Test module

Nothing in `src/main/test` or `src/main/gametest` goes into a release jar.

## Layout

| Path (under `java/<package>/<modid>/`) | Kind | Runs in |
|---|---|---|
| `tests/unit/` | JUnit tests that belong to no single feature (mod id guards, helpers) | `./gradlew test` |
| `tests/features/<feature>/` | JUnit tests of one mod feature. Create one folder for each feature | `./gradlew test` |
| `tests/support/` | Shared JUnit fixtures, for example `MinecraftBootstrap` | - |
| `tests/reference/` | Examples of what JUnit can do with game classes. The setup script removes them | `./gradlew test` |
| `content/` | Blocks, items and block entities for manual checks. They exist only in `runTest` | `./gradlew runTest` |
| `scenarios/` | In-game scripts, selected by name when the game starts | `./gradlew runTest -Pscenarios=...` |

`src/main/gametest` is a separate module for `@GameTest` tests on a headless dedicated server
(`./gradlew runGameTestServer`). Put the tests of a feature in
`src/main/gametest/java/<package>/<modid>/features/<feature>/`. That module cannot see `content/`
or `scenarios/`.

## Scenarios

A scenario is a client-side script for `runTest`: a list of steps that run one per client tick.
It implements `Scenario` and is listed by name in `Scenarios.ALL`. It runs only when its name is
in `-Pscenarios`. Without the property, `runTest` is a plain game for manual testing.

```bash
./gradlew runTest -Pscenarios=name:16 -PautoExit
./gradlew runTest -Pscenarios=first,second:arg1:arg2 -PquickWorld="New World"
```

| Property | Meaning |
|---|---|
| `-Pscenarios` | Comma-separated names. A colon separates the arguments of a name. Scenarios run in this order |
| `-PquickWorld` | Optional. Run in this existing save from `run/saves/` instead of a fresh flat world |
| `-PautoExit` | Close the game after the last scenario. `runTest` then fails if a scenario has no result or did not pass. Without it, the game stays open |

- Without `-PquickWorld`, the runner deletes `run/saves/scenarios` and creates it again: superflat,
  creative, peaceful, cheats on, seed 0, no structures, and no daylight, weather or mob spawning.
- With `-Pscenarios`, the game window never appears: no window, no taskbar button, no focus, no cursor.
  Real keyboard and mouse input is dropped. Scenarios that need input call `mc().keyboardHandler` or
  `mc().mouseHandler` directly. Without `-PautoExit`, the window and the input come back after the last scenario.
- For that, the run sets `earlyWindowControl = false` in `run/config/fml.toml` and puts the file back
  afterwards (`HiddenWindowMixin` explains why). A run that was killed leaves a backup, which the next
  `runClient` or `runTest` restores. `./gradlew restoreFmlConfig` does the same by hand.
- The runner waits until the player is in a world, plus 100 ticks.
- After the last step, and also after a failure, the scenario cleans up: its `ctx.cleanup` actions
  run in reverse order, then every block set with `ctx.setBlock` gets its old state back.
  The next scenario starts only after that.
- The result of each scenario is in `run/scenario-results/<name>.txt`: `PASS` or `FAIL at step <n>: <error>`, one line for each run of the name.
- `ctx.screenshot("x")` saves `run/screenshots/<name>_x.png`.
- The log has `[scenario]` lines for each start and result.
- An unknown name stops the game during mod loading, and the error lists the known names. With `-PautoExit` the game exits with code 1 instead of waiting on the error screen.

`Steps` has `then` (run once), `waitTicks` and `until` (wait for a condition, fail on timeout).
`ScenarioContext` gives:

- `mc()` and `arg(i, fallback)`;
- `origin()`, the player's feet position at the start. Build at an offset from it;
- `setBlock(pos, state)`, which the cleanup undoes. Block entity data is not restored;
- `cleanup(player -> ...)` for everything else: entities, items, game rules;
- `onServer(player -> ...)` to run code on the server thread;
- `screenshot(name)`.

Rules for agents:

1. Before you write a scenario, read `Scenarios.ALL`. Reuse an existing scenario with other arguments when you can.
2. Give a new scenario arguments instead of hard-coded values, so that the next run can reuse it.
3. Keep scenarios in the repository. Do not delete them after a test session.
4. A scenario cleans up after itself: place blocks with `ctx.setBlock` and register a `ctx.cleanup` for anything else it changes.
5. Do not put test-only code in `src/main/java`, `client` or `server`. Use `content/` or `scenarios/`.
