package dev.sinecraft.autoupgrade.client.mixin;

import dev.sinecraft.autoupgrade.client.AutoUpgradeClient;
import net.minecraft.client.resources.language.LanguageManager;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LanguageManager.class)
public abstract class LanguageManagerMixin {
	@Inject(method = "onResourceManagerReload", at = @At("RETURN"))
	private void autoupgrade$installTranslations(ResourceManager resourceManager, CallbackInfo ci) {
		AutoUpgradeClient.installTranslations(((LanguageManager) (Object) this).getSelected());
	}
}
