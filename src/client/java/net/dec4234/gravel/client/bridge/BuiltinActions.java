package net.dec4234.gravel.client.bridge;

import net.dec4234.gravel.client.compat.Compat;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;

/** The base actions. Add new game actions here (or in new classes) and register them. */
public final class BuiltinActions {
	private BuiltinActions() {
	}

	public static void registerAll(ActionRegistry registry) {
		registry.register("status", BuiltinActions::status);
		registry.register("shutdown", BuiltinActions::shutdown);
	}

	private static JsonObject status(Minecraft mc, JsonObject params) {
		JsonObject o = new JsonObject();
		LocalPlayer player = mc.player;
		boolean inWorld = player != null && mc.level != null;
		o.addProperty("inWorld", inWorld);
		Screen screen = Compat.screen(mc);
		o.addProperty("screen", screen == null ? null : screen.getClass().getSimpleName());
		o.addProperty("world", WorldActions.currentWorld(mc));
		o.addProperty("worldError", WorldActions.lastError());
		o.add("serverConnection", ServerActions.statusJson(mc));
		o.add("session", SessionInfo.json(mc));
		o.addProperty("latestChatId", ChatLog.latestId());
		o.addProperty("paused", mc.isPaused());
		if (inWorld) {
			JsonObject p = new JsonObject();
			p.addProperty("name", player.getName().getString());
			p.addProperty("x", player.getX());
			p.addProperty("y", player.getY());
			p.addProperty("z", player.getZ());
			p.addProperty("yaw", player.getYRot());
			p.addProperty("pitch", player.getXRot());
			p.addProperty("health", player.getHealth());
			p.addProperty("selectedHotbarSlot", Compat.selectedSlot(player.getInventory()));
			p.add("heldItem", InventoryActions.stackJson(Compat.selectedItem(player.getInventory())));
			o.add("player", p);
		}
		if (params != null && params.has("mods")) {
			String mode = params.get("mods").getAsString();
			if (!mode.equals("summary") && !mode.equals("full")) {
				throw new IllegalArgumentException("mods must be summary or full, not '" + mode + "'");
			}
			String filter = params.has("mod") ? params.get("mod").getAsString() : null;
			o.add("mods", ModInfo.json(mode.equals("full"), filter));
		}
		return o;
	}

	private static JsonObject shutdown(Minecraft mc, JsonObject params) {
		// Let the HTTP response go out first, then stop the game on a later tick.
		mc.execute(mc::stop);
		JsonObject o = new JsonObject();
		o.addProperty("stopping", true);
		return o;
	}
}
