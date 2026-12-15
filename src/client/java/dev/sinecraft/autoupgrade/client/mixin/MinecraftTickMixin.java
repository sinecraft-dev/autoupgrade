package dev.sinecraft.autoupgrade.client.mixin;

import dev.sinecraft.autoupgrade.client.AutoUpgradeClient;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftTickMixin {
	@Inject(method = "tick", at = @At("TAIL"))
	private void autoupgrade$onClientTick(CallbackInfo ci) {
		AutoUpgradeClient.onClientTick((Minecraft) (Object) this);
	}
}
