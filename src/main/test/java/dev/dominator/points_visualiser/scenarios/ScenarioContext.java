package dev.dominator.points_visualiser.scenarios;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;


public final class ScenarioContext {

	private final Minecraft mc;
	private final String name;
	private final List<String> args;
	private final BlockPos origin;
	// Touched only on the server thread.
	private final Map<BlockPos, BlockState> originalBlocks = new LinkedHashMap<>();
	private final List<Consumer<ServerPlayer>> cleanups = new ArrayList<>();


	ScenarioContext(Minecraft mc, String name, List<String> args) {
		this.mc = mc;
		this.name = name;
		this.args = args;
		this.origin = mc.player.blockPosition();
	}

	public Minecraft mc() {
		return mc;
	}

	public List<String> args() {
		return args;
	}

	public String arg(int index, String fallback) {
		return index < args.size() ? args.get(index) : fallback;
	}

	/** The block at the player's feet when the scenario started. Build at an offset from it. */
	public BlockPos origin() {
		return origin;
	}

	/**
	 * Runs the action on the server thread with the server-side player, so it needs no cheats.
	 * It runs later, so wait in the next step, and an exception there does not fail the scenario.
	 */
	public void onServer(Consumer<ServerPlayer> action) {
		IntegratedServer server = mc.getSingleplayerServer();
		server.execute(() -> action.accept(player(server)));
	}

	/** Sets a block on the server. The cleanup puts the old block state back (block entity data is lost). */
	public void setBlock(BlockPos pos, BlockState state) {
		BlockPos at = pos.immutable();
		onServer(player -> {
			ServerLevel level = player.serverLevel();
			originalBlocks.putIfAbsent(at, level.getBlockState(at));
			level.setBlockAndUpdate(at, state);
		});
	}

	/** Undoes anything that {@link #setBlock} does not track: entities, items, game rules. */
	public void cleanup(Consumer<ServerPlayer> action) {
		cleanups.add(action);
	}

	/** Saves {@code run/screenshots/<scenario>_<shot>.png}. */
	public void screenshot(String shot) {
		Screenshot.grab(mc.gameDirectory, name + "_" + shot + ".png", mc.getMainRenderTarget(), message -> { });
	}

	CompletableFuture<Void> runCleanup() {
		IntegratedServer server = mc.getSingleplayerServer();
		return server.submit(() -> {
			ServerPlayer player = player(server);
			List<Runnable> actions = new ArrayList<>();
			for (int i = cleanups.size() - 1; i >= 0; i--) {
				Consumer<ServerPlayer> cleanup = cleanups.get(i);
				actions.add(() -> cleanup.accept(player));
			}
			// Reverse order: a block placed on another one must go first, or it drops as an item.
			List<Map.Entry<BlockPos, BlockState>> blocks = new ArrayList<>(originalBlocks.entrySet());
			for (int i = blocks.size() - 1; i >= 0; i--) {
				Map.Entry<BlockPos, BlockState> block = blocks.get(i);
				actions.add(() -> player.serverLevel().setBlockAndUpdate(block.getKey(), block.getValue()));
			}
			// One failing action must not leave the rest of the world dirty.
			// AssertionError too: the runner treats it as a normal scenario failure.
			Throwable failure = null;
			for (Runnable action : actions) {
				try {
					action.run();
				} catch (RuntimeException | AssertionError e) {
					if (failure == null) {
						failure = e;
					} else {
						failure.addSuppressed(e);
					}
				}
			}
			if (failure instanceof AssertionError error) {
				throw error;
			}
			if (failure != null) {
				throw (RuntimeException) failure;
			}
		});
	}

	private ServerPlayer player(IntegratedServer server) {
		return server.getPlayerList().getPlayer(mc.player.getUUID());
	}
}
