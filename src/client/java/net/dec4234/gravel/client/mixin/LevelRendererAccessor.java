package net.dec4234.gravel.client.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Before 1.21.2 the game has no getter for the chunk sections that it draws. Gravel reads the field. */
@Mixin(LevelRenderer.class)
public interface LevelRendererAccessor {
	//? if <=1.21.1 {
	/*@Accessor("visibleSections")
	it.unimi.dsi.fastutil.objects.ObjectArrayList<SectionRenderDispatcher.RenderSection> gravel$getVisibleSections();
	*///?}
}
