package dev.dominator.points_visualiser.mixins;

import dev.dominator.points_visualiser.Shared;
import net.minecraftforge.client.loading.NoVizFallback;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;


/**
 * Creates the game window hidden in a scenario run. With earlyWindowControl off, Forge creates the
 * window here, right after Window has set its hints. With it on, Forge's early window is on screen
 * before any mod code runs. Not a redirect in Window: Embeddium already redirects that call.
 */
@Mixin(NoVizFallback.class)
public class HiddenWindowMixin {

	@Inject(method = "windowHandoff", at = @At("HEAD"), remap = false)
	private static void hideInScenarioRun(IntSupplier width, IntSupplier height, Supplier<String> title,
		LongSupplier monitor, CallbackInfoReturnable<LongSupplier> cir) {
		if (!System.getProperty(Shared.MODID + ".scenarios", "").isBlank()) {
			GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
		}
	}
}
