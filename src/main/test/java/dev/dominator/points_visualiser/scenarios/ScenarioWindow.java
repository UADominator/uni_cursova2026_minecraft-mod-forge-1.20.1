package dev.dominator.points_visualiser.scenarios;

import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;


/**
 * Keeps a scenario run out of the user's way. HiddenWindowMixin creates the window hidden, and
 * real keyboard and mouse input is dropped: scenarios that need input call the handlers directly.
 * A window that is visible anyway (Forge's early window was on) is minimized instead. A hidden or
 * minimized window still renders at full size.
 */
final class ScenarioWindow {

	private ScenarioWindow() { }

	/** Must run on the render thread. */
	static void detach(Minecraft mc) {
		long handle = mc.getWindow().getWindow();
		GLFW.glfwSetKeyCallback(handle, null);
		GLFW.glfwSetCharModsCallback(handle, null);
		GLFW.glfwSetMouseButtonCallback(handle, null);
		GLFW.glfwSetScrollCallback(handle, null);
		GLFW.glfwSetCursorPosCallback(handle, null);
		GLFW.glfwSetDropCallback(handle, null);
		// Iconifying a hidden window would show it in the taskbar.
		if (GLFW.glfwGetWindowAttrib(handle, GLFW.GLFW_VISIBLE) == GLFW.GLFW_TRUE) {
			GLFW.glfwIconifyWindow(handle);
		}
	}

	/** Gives the window back to the user when the game stays open after the scenarios. */
	static void attach(Minecraft mc) {
		long handle = mc.getWindow().getWindow();
		mc.keyboardHandler.setup(handle);
		mc.mouseHandler.setup(handle);
		GLFW.glfwShowWindow(handle);
		GLFW.glfwRestoreWindow(handle);
	}
}
