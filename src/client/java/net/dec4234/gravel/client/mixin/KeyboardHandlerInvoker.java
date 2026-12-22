package net.dec4234.gravel.client.mixin;

import net.minecraft.client.KeyboardHandler;
//? if >=1.21.9 && <26.3
/*import net.minecraft.client.input.CharacterEvent;*/
//? if >=1.21.9
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Lets Gravel send key and text events the same way the window does. Before 26.3 these methods are private. */
@Mixin(KeyboardHandler.class)
public interface KeyboardHandlerInvoker {
	//? if >=1.21.9 {
	@Invoker("keyPress")
	void gravel$keyPress(long window, int action, KeyEvent event);
	//?} else {
	/*@Invoker("keyPress")
	void gravel$keyPress(long window, int key, int scancode, int action, int modifiers);
	*///?}

	//? if >=1.21.9 && <26.3 {
	/*@Invoker("charTyped")
	void gravel$charTyped(long window, CharacterEvent event);
	*///?} else if <1.21.9 {
	/*@Invoker("charTyped")
	void gravel$charTyped(long window, int codepoint, int modifiers);
	*///?}
}
