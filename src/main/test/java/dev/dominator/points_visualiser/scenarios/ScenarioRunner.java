package dev.dominator.points_visualiser.scenarios;

import dev.dominator.points_visualiser.Shared;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;


/**
 * Plays the scenarios named in {@code -Pscenarios=name[:arg...][,name...]}, one after another, in a
 * fresh flat world (or the {@code -PquickWorld} save). Each scenario cleans up before the next one
 * starts. With {@code -PautoExit} the game closes after the last one.
 */
@Mod.EventBusSubscriber(modid = Shared.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class ScenarioRunner {

	public static final String PROPERTY = Shared.MODID + ".scenarios";
	public static final String AUTO_EXIT_PROPERTY = Shared.MODID + ".scenarios.autoExit";
	public static final String QUICK_WORLD_PROPERTY = Shared.MODID + ".scenarios.quickWorld";

	// Chunks and the integrated server settle in the first seconds after the world opens.
	private static final int WARMUP_TICKS = 100;
	// A world that is not open after 3 minutes never opens, for example a -PquickWorld save that does not exist.
	private static final int WORLD_TIMEOUT_TICKS = 3 * 60 * 20;

	private static List<Selected> selected = List.of();
	private static int current;
	private static int worldWaitTicks;
	private static int inWorldTicks;
	private static Boolean pauseOnLostFocus;
	private static boolean worldRequested;
	private static Steps steps;
	private static ScenarioContext ctx;
	private static String result;
	private static CompletableFuture<Void> cleanup;


	private ScenarioRunner() { }

	@SubscribeEvent
	public static void onClientTick(TickEvent.ClientTickEvent event) {
		if (event.phase != TickEvent.Phase.END || current >= selected.size()) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		// Unattended runs lose window focus, and a paused game stops ticking the scenario.
		if (pauseOnLostFocus == null) {
			pauseOnLostFocus = mc.options.pauseOnLostFocus;
		}
		mc.options.pauseOnLostFocus = false;
		// If the user restores the window by hand, closing a screen grabs the cursor while it is active.
		if (mc.mouseHandler.isMouseGrabbed()) {
			mc.mouseHandler.releaseMouse();
		}
		// Any menu, not just TitleScreen: a fresh run/ folder opens on the accessibility onboarding screen.
		if (!worldRequested && System.getProperty(QUICK_WORLD_PROPERTY) == null
			&& mc.level == null && mc.getOverlay() == null) {
			worldRequested = true;
			createWorld(mc);
			return;
		}
		if (mc.player == null || mc.level == null || mc.getSingleplayerServer() == null) {
			if (mc.getOverlay() == null && ++worldWaitTicks >= WORLD_TIMEOUT_TICKS) {
				Shared.LOGGER.error("[scenario] no world opened in {} ticks", WORLD_TIMEOUT_TICKS);
				abort(mc);
			}
			return;
		}
		if (++inWorldTicks < WARMUP_TICKS) {
			return;
		}

		Selected scenario = selected.get(current);
		if (cleanup != null) {
			if (cleanup.isDone()) {
				finish(mc, scenario);
			}
			return;
		}
		try {
			if (steps == null) {
				Shared.LOGGER.info("[scenario] {} {}: start", scenario.name, scenario.args);
				steps = new Steps();
				ctx = new ScenarioContext(mc, scenario.name, scenario.args);
				scenario.scenario.build(steps, ctx);
			}
			if (steps.tick()) {
				startCleanup("PASS");
			}
		} catch (RuntimeException | AssertionError failure) {
			Shared.LOGGER.error("[scenario] {} failed", scenario.name, failure);
			startCleanup("FAIL at step " + steps.index() + ": " + failure);
		}
	}

	private static void createWorld(Minecraft mc) {
		try {
			ScenarioWorld.createFresh(mc);
		} catch (IOException | RuntimeException e) {
			Shared.LOGGER.error("[scenario] cannot create the scenario world", e);
			abort(mc);
		}
	}

	private static void abort(Minecraft mc) {
		if (Boolean.getBoolean(AUTO_EXIT_PROPERTY)) {
			System.exit(1);
		}
		end(mc);
	}

	private static void end(Minecraft mc) {
		current = selected.size();
		mc.options.pauseOnLostFocus = pauseOnLostFocus;
		if (Boolean.getBoolean(AUTO_EXIT_PROPERTY)) {
			mc.stop();
		} else {
			ScenarioWindow.attach(mc);
		}
	}

	private static void startCleanup(String outcome) {
		result = outcome;
		cleanup = ctx.runCleanup();
	}

	private static void finish(Minecraft mc, Selected scenario) {
		try {
			cleanup.join();
		} catch (CompletionException e) {
			Shared.LOGGER.error("[scenario] {} cleanup failed", scenario.name, e.getCause());
			result += "; cleanup failed: " + e.getCause();
		}
		Shared.LOGGER.info("[scenario] {}: {}", scenario.name, result);
		try {
			// Append: a name can run more than once, and a later PASS must not hide an earlier FAIL.
			Files.writeString(resultFile(mc, scenario.name), result + System.lineSeparator(), StandardCharsets.UTF_8,
				StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException e) {
			Shared.LOGGER.error("[scenario] cannot write the result of {}", scenario.name, e);
		}
		steps = null;
		ctx = null;
		cleanup = null;
		current++;
		if (current < selected.size()) {
			return;
		}
		end(mc);
	}

	private static Path resultFile(Minecraft mc, String name) throws IOException {
		Path dir = mc.gameDirectory.toPath().resolve("scenario-results");
		Files.createDirectories(dir);
		return dir.resolve(name + ".txt");
	}

	public static List<Selected> parse(String value, Map<String, Scenario> known) {
		List<Selected> result = new ArrayList<>();
		for (String entry : value.split(",")) {
			if (entry.isBlank()) {
				continue;
			}
			List<String> parts = Arrays.asList(entry.trim().split(":"));
			Scenario scenario = known.get(parts.get(0));
			if (scenario == null) {
				throw new IllegalArgumentException("Unknown scenario '" + parts.get(0) + "' in -Pscenarios. Known: "
					+ new TreeSet<>(known.keySet()));
			}
			result.add(new Selected(parts.get(0), scenario, List.copyOf(parts.subList(1, parts.size()))));
		}
		return List.copyOf(result);
	}


	public record Selected(String name, Scenario scenario, List<String> args) { }


	/** Parses during mod loading, so a misspelt name stops the game before a world loads. */
	@Mod.EventBusSubscriber(modid = Shared.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
	public static final class Setup {

		private Setup() { }

		@SubscribeEvent
		public static void onClientSetup(FMLClientSetupEvent event) throws IOException {
			try {
				selected = parse(System.getProperty(PROPERTY, ""), Scenarios.ALL);
			} catch (IllegalArgumentException e) {
				if (!Boolean.getBoolean(AUTO_EXIT_PROPERTY)) {
					// HiddenWindowMixin hid the window, and Forge's error screen must be visible.
					Minecraft mc = Minecraft.getInstance();
					mc.execute(() -> ScenarioWindow.attach(mc));
					throw e;
				}
				// Forge would show its error screen and wait for a click that an unattended run never makes.
				Shared.LOGGER.error("[scenario] {}", e.getMessage());
				System.exit(1);
			}
			if (selected.isEmpty()) {
				return;
			}
			// A result left by an earlier run must not pass for this one.
			for (Selected s : selected) {
				Files.deleteIfExists(resultFile(Minecraft.getInstance(), s.name));
			}
			Shared.LOGGER.info("[scenario] selected: {}", selected.stream().map(Selected::name).toList());
			event.enqueueWork(() -> ScenarioWindow.detach(Minecraft.getInstance()));
		}
	}
}
