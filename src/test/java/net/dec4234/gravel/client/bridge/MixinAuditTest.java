package net.dec4234.gravel.client.bridge;

import org.junit.jupiter.api.Test;
import org.spongepowered.asm.mixin.MixinEnvironment;

/**
 * Applies every Gravel mixin to its target class. A mixin whose target method or field is not in this Minecraft
 * version fails here, so each version's build finds it before the game starts.
 */
class MixinAuditTest {
	@Test
	void allMixinsApply() {
		MixinEnvironment.getCurrentEnvironment().audit();
	}
}
