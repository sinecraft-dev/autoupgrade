package dev.sinecraft.autoupgrade.neoforge;

import com.mojang.blaze3d.platform.InputConstants;
import dev.sinecraft.autoupgrade.client.ClientRuntime;
import dev.sinecraft.autoupgrade.core.AutoUpgradeConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

@Mod(AutoUpgradeNeoForge.MOD_ID)
public final class AutoUpgradeNeoForge {
	public static final String MOD_ID = AutoUpgradeConstants.MOD_ID;

	public AutoUpgradeNeoForge() {
		if (net.minecraftforge.fml.loading.FMLEnvironment.dist.isClient()) {
			FMLJavaModLoadingContext.get().getModEventBus().addListener(ClientEvents::onRegisterKeyMappings);
			MinecraftForge.EVENT_BUS.addListener(ClientEvents::onClientTick);
		}
		MinecraftForge.EVENT_BUS.addListener(ServerEvents::onServerStarting);
		MinecraftForge.EVENT_BUS.addListener(ServerEvents::onServerStopped);
	}

	public static final class ServerEvents {
		private ServerEvents() {
		}

		private static void onServerStarting(net.minecraftforge.event.server.ServerStartingEvent event) {
			if (!event.getServer().isDedicatedServer()) {
				return;
			}
			dev.sinecraft.autoupgrade.core.AutoUpgradeServerRuntime.start(dev.sinecraft.autoupgrade.core.GameContext.forCurrentInstance(
				event.getServer().getServerDirectory().toPath(), "neoforge", "47.1.106"));
		}

		private static void onServerStopped(net.minecraftforge.event.server.ServerStoppedEvent event) {
			if (event.getServer().isDedicatedServer()) {
				dev.sinecraft.autoupgrade.core.AutoUpgradeServerRuntime.stop();
			}
		}
	}

	public static final class ClientEvents {
		private static final String LOADER_NAME = AutoUpgradeConstants.LOADER_NEOFORGE;
		private static final String CATEGORY = "key.category.autoupgrade.main";
		private static final String FALLBACK_LOADER_VERSION = "47.1.106";

		private static KeyMapping openConfig;
		private static KeyMapping checkUpdates;
		private static KeyMapping restart;
		private static boolean keysRegistered;
		private static String loaderVersion;

		private ClientEvents() {
		}

		private static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
			if (keysRegistered) {
				return;
			}
			int unbound = InputConstants.UNKNOWN.getValue();
			openConfig = new KeyMapping("key.autoupgrade.open_config", InputConstants.Type.KEYSYM, unbound, CATEGORY);
			checkUpdates = new KeyMapping("key.autoupgrade.check_updates", InputConstants.Type.KEYSYM, unbound, CATEGORY);
			restart = new KeyMapping("key.autoupgrade.restart", InputConstants.Type.KEYSYM, unbound, CATEGORY);
			event.register(openConfig);
			event.register(checkUpdates);
			event.register(restart);
			keysRegistered = true;
		}

		private static void onClientTick(TickEvent.ClientTickEvent event) {
			if (event.phase != TickEvent.Phase.END) {
				return;
			}
			Minecraft minecraft = Minecraft.getInstance();
			ClientRuntime.initialize(minecraft, LOADER_NAME, resolveLoaderVersion());
			ClientRuntime.tick(minecraft);
			if (!keysRegistered) {
				return;
			}
			while (openConfig.consumeClick()) {
				ClientRuntime.openConfig(minecraft, null);
			}
			while (checkUpdates.consumeClick()) {
				ClientRuntime.startCheck(minecraft, false, false, true, null);
			}
			while (restart.consumeClick()) {
				ClientRuntime.openRestartConfirm(minecraft, null);
			}
		}

		private static String resolveLoaderVersion() {
			if (loaderVersion != null) {
				return loaderVersion;
			}
			String resolved = FALLBACK_LOADER_VERSION;
			try {
				resolved = ModList.get().getMods().stream()
					.filter(info -> LOADER_NAME.equals(info.getModId()) || "forge".equals(info.getModId()))
					.map(info -> info.getVersion() == null ? null : info.getVersion().toString())
					.filter(version -> version != null && !version.isBlank())
					.findFirst()
					.orElse(FALLBACK_LOADER_VERSION);
			} catch (RuntimeException | LinkageError ignored) {
			}
			loaderVersion = resolved;
			return loaderVersion;
		}
	}
}


