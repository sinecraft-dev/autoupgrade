package dev.sinecraft.autoupgrade.neoforge;

import dev.sinecraft.autoupgrade.core.AutoUpgradeServerRuntime;
import dev.sinecraft.autoupgrade.core.GameContext;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

@EventBusSubscriber(modid = AutoUpgradeNeoForge.MOD_ID)
public final class AutoUpgradeNeoForgeServer {
	private AutoUpgradeNeoForgeServer() {
	}

	@SubscribeEvent
	static void onServerStarting(ServerStartingEvent event) {
		MinecraftServer server = event.getServer();
		if (!server.isDedicatedServer()) {
			return;
		}
		AutoUpgradeServerRuntime.start(GameContext.forCurrentInstance(server.getServerDirectory(), AutoUpgradeNeoForge.LOADER_NAME, AutoUpgradeNeoForge.resolveLoaderVersion()));
	}

	@SubscribeEvent
	static void onServerStopping(ServerStoppingEvent event) {
		if (event.getServer().isDedicatedServer()) {
			AutoUpgradeServerRuntime.stop();
		}
	}
}
