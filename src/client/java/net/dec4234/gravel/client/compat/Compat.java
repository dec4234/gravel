package net.dec4234.gravel.client.compat;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.InputConstants;
import net.dec4234.gravel.client.mixin.KeyboardHandlerInvoker;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.storage.loot.LootTable;
import java.util.Optional;
//? if <=1.21.1
/*import net.dec4234.gravel.client.mixin.LevelRendererAccessor;*/
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import java.util.function.Consumer;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.ChatScreen;
//? if >=1.21.4 {
import net.minecraft.client.gui.components.AbstractScrollArea;
//?} else
/*import net.minecraft.client.gui.components.AbstractSelectionList;*/
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
//? if >=1.21.9 && <26.3
/*import net.minecraft.client.input.CharacterEvent;*/
//? if >=1.21.9 {
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
//?}
import net.minecraft.world.entity.Entity;
import com.mojang.authlib.GameProfile;
import java.util.UUID;
import net.minecraft.client.player.LocalPlayer;
//? if >=26.3
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

//? if >=26.3 {
import org.lwjgl.sdl.SDLKeyboard;
//?} else
/*import org.lwjgl.glfw.GLFW;*/

import java.util.List;

/**
 * The Minecraft calls that are different between the Minecraft versions that Gravel builds for. The other classes
 * call these methods, so that most version conditions (the Stonecutter {@code //?} comments) are in this class.
 */
public final class Compat {
	private Compat() {
	}

	// ---------------------------------------------------------------- ids

	/** The id of a registry key, for example minecraft:stone. */
	public static Identifier id(ResourceKey<?> key) {
		//? if >=1.21.11 {
		return key.identifier();
		//?} else
		/*return key.location();*/
	}

	/** The ids in a registry that the server loads with the data packs (loot tables, item modifiers, predicates). */
	@SuppressWarnings({"unchecked", "rawtypes"})
	public static List<Identifier> reloadableIds(MinecraftServer server, ResourceKey<? extends Registry<?>> key) {
		//? if >1.21.4 {
		return server.reloadableRegistries().lookup().lookupOrThrow((ResourceKey) key).listElementIds()
				.map(k -> id((ResourceKey<?>) k)).toList();
		//?} else
		/*return List.copyOf(server.reloadableRegistries().getKeys(key));*/
	}

	/**
	 * A loot table key as an Optional: empty if the block or entity drops nothing. Before 1.21.2 the game uses the
	 * empty loot table for that, not an empty Optional.
	 */
	//? if >1.21.1 {
	public static Optional<ResourceKey<LootTable>> lootTable(Optional<ResourceKey<LootTable>> table) {
		return table;
	}
	//?} else {
	/*public static Optional<ResourceKey<LootTable>> lootTable(ResourceKey<LootTable> table) {
		return Optional.of(table).filter(t -> t != net.minecraft.world.level.storage.loot.BuiltInLootTables.EMPTY);
	}
	*///?}

	/** The lowest block Y of a level. */
	public static int minY(LevelHeightAccessor level) {
		//? if >1.21.1 {
		return level.getMinY();
		//?} else
		/*return level.getMinBuildHeight();*/
	}

	/** The highest block Y of a level (the top block, not one above it). */
	public static int maxY(LevelHeightAccessor level) {
		//? if >1.21.1 {
		return level.getMaxY();
		//?} else
		/*return level.getMaxBuildHeight() - 1;*/
	}

	// ---------------------------------------------------------------- screens

	/** The open screen, or null. */
	public static Screen screen(Minecraft mc) {
		//? if >=26.2 {
		return mc.gui.screen();
		//?} else
		/*return mc.screen;*/
	}

	/** True while a loading overlay (the resource loading screen) covers the game. */
	public static boolean loadingOverlay(Minecraft mc) {
		//? if >=26.2 {
		return mc.gui.overlay() != null;
		//?} else
		/*return mc.getOverlay() != null;*/
	}

	/** Opens a screen. Null closes the open screen. */
	public static void setScreen(Minecraft mc, Screen screen) {
		//? if >=26.2 {
		mc.gui.setScreen(screen);
		//?} else
		/*mc.setScreen(screen);*/
	}

	/**
	 * Opens the chat screen with some text in its input box. Text that starts with "/" opens it as a command.
	 * Empty text opens an empty chat.
	 */
	public static void openChat(Minecraft mc, String text) {
		boolean command = text.startsWith("/");
		//? if >=26.2 {
		ChatComponent.ChatMethod method = command ? ChatComponent.ChatMethod.COMMAND : ChatComponent.ChatMethod.MESSAGE;
		if (text.isEmpty()) {
			mc.gui.openChatScreen(method);
		} else {
			// The command method already shows the "/" prefix, so do not add it twice.
			mc.gui.openChatAndAddText(method, command ? text.substring(1) : text);
		}
		//?} else if >=1.21.11 {
		/*setScreen(mc, new ChatScreen(text, false));
		*///?} else
		/*setScreen(mc, new ChatScreen(text));*/
	}

	// ---------------------------------------------------------------- HUD

	/** The object that draws the HUD (title, action bar, boss bars, tab list). */
	public static Hud hud(Minecraft mc) {
		//? if >=26.2 {
		return mc.gui.hud;
		//?} else
		/*return mc.gui;*/
	}

	/** True if the HUD is hidden (F1). */
	public static boolean hudHidden(Minecraft mc) {
		//? if >=26.2 {
		return mc.gui.hud.isHidden();
		//?} else
		/*return mc.options.hideGui;*/
	}

	/** Hides or shows the HUD, like F1. */
	public static void toggleHud(Minecraft mc) {
		//? if >=26.2 {
		mc.gui.hud.toggle();
		//?} else
		/*mc.options.hideGui = !mc.options.hideGui;*/
	}

	// ---------------------------------------------------------------- keyboard

	/** The key binding with this name (for example key.jump), or null. */
	public static KeyMapping keyMapping(String name) {
		//? if >1.21.1 {
		return KeyMapping.get(name);
		//?} else {
		/*Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.options == null) {
			return null;
		}
		for (KeyMapping mapping : mc.options.keyMappings) {
			if (mapping.getName().equals(name)) {
				return mapping;
			}
		}
		return null;
		*///?}
	}

	public static boolean isVisible(AbstractWidget widget) {
		//? if >=26.4 {
		/*return widget.isVisible();
		*///?} else
		return widget.visible;
	}

	/** Sends one keyboard key down or up event, the same way the window does for a real key. */
	public static void keyPress(Minecraft mc, InputConstants.Key key, boolean down, int modifiers) {
		int action = down ? InputConstants.PRESS : InputConstants.RELEASE;
		KeyboardHandlerInvoker keyboard = (KeyboardHandlerInvoker) mc.keyboardHandler;
		//? if >=26.3 {
		// SDL: the key value is the scancode.
		int scancode = key.getValue();
		int keycode = SDLKeyboard.SDL_GetKeyFromScancode(scancode, (short) modifiers, true);
		//? if >=26.4 {
		/*keyboard.gravel$keyPress(mc.getWindow().handle(), action, new KeyEvent(scancode, keycode, modifiers, false));
		*///?} else
		keyboard.gravel$keyPress(mc.getWindow().handle(), action, new KeyEvent(scancode, keycode, modifiers));
		//?} else if >=1.21.9 {
		/*// GLFW: the key value is the key code.
		int keycode = key.getValue();
		int scancode = GLFW.glfwGetKeyScancode(keycode);
		keyboard.gravel$keyPress(mc.getWindow().handle(), action, new KeyEvent(keycode, scancode, modifiers));
		*///?} else {
		/*int keycode = key.getValue();
		int scancode = GLFW.glfwGetKeyScancode(keycode);
		keyboard.gravel$keyPress(mc.getWindow().getWindow(), keycode, scancode, action, modifiers);
		*///?}
	}

	/** Types text into the focused widget of the open screen, like real keyboard text input. */
	public static void typeText(Minecraft mc, String text) {
		//? if >=26.3 {
		mc.keyboardHandler.textInput(mc.getWindow().handle(), text);
		//?} else {
		/*KeyboardHandlerInvoker keyboard = (KeyboardHandlerInvoker) mc.keyboardHandler;
		//? if >=26.1 {
		long window = mc.getWindow().handle();
		text.codePoints().forEach(c -> keyboard.gravel$charTyped(window, new CharacterEvent(c)));
		//?} else if >=1.21.9 {
		/^long window = mc.getWindow().handle();
		text.codePoints().forEach(c -> keyboard.gravel$charTyped(window, new CharacterEvent(c, 0)));
		^///?} else {
		/^long window = mc.getWindow().getWindow();
		text.codePoints().forEach(c -> keyboard.gravel$charTyped(window, c, 0));
		^///?}
		*///?}
	}

	/** The shift, control, alt and super key modifier bits. */
	public static final int MOD_SHIFT = 0x1;
	public static final int MOD_CONTROL = 0x2;
	public static final int MOD_ALT = 0x4;
	public static final int MOD_SUPER = 0x8;

	// ---------------------------------------------------------------- mouse

	/** A mouse button press on a screen or widget. @return true if it used the click */
	public static boolean mouseClicked(GuiEventListener target, double x, double y, int button, int modifiers,
									   boolean doubleClick) {
		//? if >=1.21.9 {
		return target.mouseClicked(new MouseButtonEvent(x, y, new MouseButtonInfo(button, modifiers)), doubleClick);
		//?} else
		/*return target.mouseClicked(x, y, button);*/
	}

	/** A mouse button release on a screen or widget. @return true if it used the release */
	public static boolean mouseReleased(GuiEventListener target, double x, double y, int button, int modifiers) {
		//? if >=1.21.9 {
		return target.mouseReleased(new MouseButtonEvent(x, y, new MouseButtonInfo(button, modifiers)));
		//?} else
		/*return target.mouseReleased(x, y, button);*/
	}

	/** A mouse move with a button held, on a screen or widget. @return true if it used the drag */
	public static boolean mouseDragged(GuiEventListener target, double x, double y, int button, int modifiers,
									   double dx, double dy) {
		//? if >=1.21.9 {
		return target.mouseDragged(new MouseButtonEvent(x, y, new MouseButtonInfo(button, modifiers)), dx, dy);
		//?} else
		/*return target.mouseDragged(x, y, button, dx, dy);*/
	}

	/** True if the element is a list or area with a scroll bar. */
	public static boolean isScrollArea(GuiEventListener e) {
		//? if >=1.21.4 {
		return e instanceof AbstractScrollArea;
		//?} else
		/*return e instanceof AbstractSelectionList<?>;*/
	}

	/** How far a scroll area is scrolled, in pixels. Only call it for an element that {@link #isScrollArea} accepts. */
	public static double scrollAmount(GuiEventListener area) {
		//? if >=1.21.4 {
		return ((AbstractScrollArea) area).scrollAmount();
		//?} else
		/*return ((AbstractSelectionList<?>) area).getScrollAmount();*/
	}

	/** How far a scroll area can scroll, in pixels. */
	public static int maxScrollAmount(GuiEventListener area) {
		//? if >=1.21.4 {
		return ((AbstractScrollArea) area).maxScrollAmount();
		//?} else
		/*return ((AbstractSelectionList<?>) area).getMaxScroll();*/
	}

	/** Scrolls a scroll area. The game clamps the value. */
	public static void setScrollAmount(GuiEventListener area, double amount) {
		//? if >=1.21.4 {
		((AbstractScrollArea) area).setScrollAmount(amount);
		//?} else
		/*((AbstractSelectionList<?>) area).setScrollAmount(amount);*/
	}

	/** Lets go of a slider with the left mouse button, which applies its value. */
	public static void releaseSlider(AbstractSliderButton slider, double x, double y) {
		//? if >=1.21.9 {
		slider.onRelease(new MouseButtonEvent(x, y, new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0)));
		//?} else
		/*slider.onRelease(x, y);*/
	}

	// ---------------------------------------------------------------- player

	/** The selected hotbar slot (0-8). */
	public static int selectedSlot(Inventory inventory) {
		//? if >1.21.4 {
		return inventory.getSelectedSlot();
		//?} else
		/*return inventory.selected;*/
	}

	/** Selects a hotbar slot (0-8). */
	public static void setSelectedSlot(Inventory inventory, int slot) {
		//? if >1.21.4 {
		inventory.setSelectedSlot(slot);
		//?} else
		/*inventory.selected = slot;*/
	}

	/** The item in the selected hotbar slot. */
	public static ItemStack selectedItem(Inventory inventory) {
		//? if >1.21.4 {
		return inventory.getSelectedItem();
		//?} else
		/*return inventory.getSelected();*/
	}

	/** Leaves the world or server, and saves a singleplayer world. Shows the saving screen while it saves. */
	public static void leaveWorld(Minecraft mc) {
		//? if >1.21.4 {
		mc.disconnectWithSavingScreen();
		//?} else {
		/*if (mc.level != null) {
			mc.level.disconnect();
		}
		mc.disconnect(new GenericMessageScreen(Component.translatable("menu.savingLevel")));
		*///?}
	}

	/** The name in a player profile. */
	public static String profileName(GameProfile profile) {
		//? if >=1.21.9 {
		return profile.name();
		//?} else
		/*return profile.getName();*/
	}

	/** The UUID in a player profile. */
	public static UUID profileId(GameProfile profile) {
		//? if >=1.21.9 {
		return profile.id();
		//?} else
		/*return profile.getId();*/
	}

	/** True if the player can reach the entity with an attack or use, with some extra distance. */
	public static boolean canReach(LocalPlayer player, Entity target, double extra) {
		//? if >=1.21.9 {
		return player.isWithinEntityInteractionRange(target, extra);
		//?} else
		/*return player.canInteractWithEntity(target, extra);*/
	}

	/** Swings the main hand after an attack, as a real attack does (the animation and the packet to the server). */
	public static void swingAttack(LocalPlayer player) {
		//? if >=26.3 {
		player.swing(InteractionHand.MAIN_HAND, player.getMainHandItem().getAttackAnimation(), false);
		player.connection.send(ServerboundPunchPacket.INSTANCE);
		//?} else
		/*player.swing(InteractionHand.MAIN_HAND);*/
	}

	// ---------------------------------------------------------------- rendering

	/** The frame buffer of the game window. */
	public static RenderTarget mainRenderTarget(Minecraft mc) {
		//? if >=26.2 {
		return mc.gameRenderer.mainRenderTarget();
		//?} else
		/*return mc.getMainRenderTarget();*/
	}

	/** Copies the game window into an image and gives it to the callback (later on new versions). */
	public static void takeScreenshot(RenderTarget target, Consumer<NativeImage> callback) {
		//? if >1.21.4 {
		Screenshot.takeScreenshot(target, callback);
		//?} else
		/*callback.accept(Screenshot.takeScreenshot(target));*/
	}

	/** The block position where a chunk section starts. */
	public static BlockPos renderOrigin(SectionRenderDispatcher.RenderSection section) {
		//? if >1.21.4 {
		return section.getRenderOrigin();
		//?} else
		/*return section.getOrigin();*/
	}

	/** The chunk sections drawn in the last frame (the "C:" value on the F3 screen). */
	public static List<SectionRenderDispatcher.RenderSection> visibleSections(Minecraft mc) {
		//? if >=26.2 {
		return mc.levelRenderer.visibleSections();
		//?} else if >1.21.1 {
		/*return mc.levelRenderer.getVisibleSections();
		*///?} else
		/*return ((LevelRendererAccessor) mc.levelRenderer).gravel$getVisibleSections();*/
	}

	/** The number of chunk sections waiting to be built. */
	public static int sectionCompileQueue(Minecraft mc) {
		//? if >=26.2 {
		return mc.levelRenderer.sectionRenderDispatcher().getCompileQueueSize();
		//?} else if >1.21.4 {
		/*return mc.levelRenderer.getSectionRenderDispatcher().getCompileQueueSize();
		*///?} else
		/*return mc.levelRenderer.getSectionRenderDispatcher().getToBatchCount();*/
	}

	/** The number of chunk sections that are built and drawn. */
	public static int countRenderedSections(Minecraft mc) {
		//? if >=26.2 {
		return mc.levelExtractor.countRenderedSections();
		//?} else
		/*return mc.levelRenderer.countRenderedSections();*/
	}

	/** Builds all chunk sections again (like F3+A). */
	public static void reloadAllChunks(Minecraft mc) {
		//? if >=26.2 {
		mc.levelExtractor.allChanged();
		//?} else
		/*mc.levelRenderer.allChanged();*/
	}

	//? if >=26.4 {
	/*public static String debugFact(String label, java.util.function.Consumer<net.minecraft.client.gui.components.debug.DebugFact> writer) {
		var fact = new net.minecraft.client.gui.components.debug.DebugFact();
		writer.accept(fact);
		return label + ": " + fact.result().getString();
	}
	*///?}

	/** The chunk section line of the F3 screen. */
	public static String sectionStatistics(Minecraft mc) {
		//? if >=26.4 {
		/*var stats = new java.util.StringJoiner(", ");
		mc.levelExtractor.sectionStatistics((label, writer) -> stats.add(debugFact(label, writer)));
		return stats.toString();
		*///?} else if >=26.2 {
		return mc.levelExtractor.sectionStatistics();
		//?} else
		/*return mc.levelRenderer.getSectionStatistics();*/
	}
}
