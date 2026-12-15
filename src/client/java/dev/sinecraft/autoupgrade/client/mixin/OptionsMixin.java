package dev.sinecraft.autoupgrade.client.mixin;

import dev.sinecraft.autoupgrade.client.AutoUpgradeClient;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Options.class)
public abstract class OptionsMixin {
	@Mutable
	@Shadow
	@Final
	public KeyMapping[] keyMappings;

	@Inject(method = "load()V", at = @At("HEAD"))
	private void autoupgrade$appendKeyMappings(CallbackInfo ci) {
		this.keyMappings = AutoUpgradeClient.appendKeyMappings(this.keyMappings);
	}
}
