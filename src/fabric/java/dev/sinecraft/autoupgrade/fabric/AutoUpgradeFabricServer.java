package dev.sinecraft.autoupgrade.fabric;

import dev.sinecraft.autoupgrade.core.AutoUpgradeConstants;
import dev.sinecraft.autoupgrade.core.AutoUpgradeServerRuntime;
import dev.sinecraft.autoupgrade.core.GameContext;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;

public final class AutoUpgradeFabricServer implements ModInitializer {
	@Override
	public void onInitialize() {
		FabricLoader loader = FabricLoader.getInstance();
		if (loader.getEnvironmentType() != EnvType.SERVER) {
			return;
		}
		String loaderVersion = loader.getModContainer("fabricloader")
			.map(container -> container.getMetadata().getVersion().getFriendlyString())
			.orElse(AutoUpgradeConstants.LOADER_VERSION);
		AutoUpgradeServerRuntime.start(GameContext.forCurrentInstance(loader.getGameDir(), AutoUpgradeConstants.LOADER_FABRIC, loaderVersion));
	}
}
