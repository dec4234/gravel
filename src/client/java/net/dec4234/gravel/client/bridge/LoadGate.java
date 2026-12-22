package net.dec4234.gravel.client.bridge;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.dec4234.gravel.client.compat.Compat;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.List;

/**
 * Runs tasks on the client thread when the game shows no loading overlay (the resource loading screen at startup
 * or after a resource reload). A world that opens under the overlay can lock the client: before 26.1 the world load
 * waits on the client thread until the overlay is gone, and the overlay cannot finish while it waits.
 */
final class LoadGate {
	private static final List<Runnable> WAITING = new ArrayList<>();
	private static boolean registered;

	private LoadGate() {
	}

	/** Runs the task on a later tick, after the loading overlay is gone. Call it on the client thread. */
	static void run(Minecraft mc, Runnable task) {
		if (!registered) {
			registered = true;
			ClientTickEvents.END_CLIENT_TICK.register(LoadGate::tick);
		}
		if (!Compat.loadingOverlay(mc)) {
			mc.execute(task);
		} else {
			WAITING.add(task);
		}
	}

	private static void tick(Minecraft mc) {
		if (WAITING.isEmpty() || Compat.loadingOverlay(mc)) {
			return;
		}
		List<Runnable> ready = List.copyOf(WAITING);
		WAITING.clear();
		ready.forEach(mc::execute);
	}
}
