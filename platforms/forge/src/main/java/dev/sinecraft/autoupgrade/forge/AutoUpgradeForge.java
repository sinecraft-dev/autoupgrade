package dev.sinecraft.autoupgrade.forge;

import com.mojang.blaze3d.platform.InputConstants;
import dev.sinecraft.autoupgrade.client.ClientRuntime;
import dev.sinecraft.autoupgrade.core.AutoUpgradeConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.listener.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

@Mod(AutoUpgradeForge.MOD_ID)
public final class AutoUpgradeForge {
	public static final String MOD_ID = AutoUpgradeConstants.MOD_ID;

	public AutoUpgradeForge(FMLJavaModLoadingContext context) {
	}

	@Mod.EventBusSubscriber(modid = MOD_ID, value = Dist.CLIENT)
	public static final class ClientEvents {
		private static final String LOADER_NAME = AutoUpgradeConstants.LOADER_FORGE;
		private static final String FALLBACK_LOADER_VERSION = "67.0.2";

		private static KeyMapping openConfig;
		private static KeyMapping checkUpdates;
		private static KeyMapping restart;
		private static boolean keysRegistered;
		private static String loaderVersion;

		private ClientEvents() {
		}

		@SubscribeEvent
		public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
			if (keysRegistered) {
				return;
			}
			KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
			int unbound = InputConstants.UNKNOWN.getValue();
			openConfig = new KeyMapping("key.autoupgrade.open_config", InputConstants.Type.KEYBOARD, unbound, category);
			checkUpdates = new KeyMapping("key.autoupgrade.check_updates", InputConstants.Type.KEYBOARD, unbound, category);
			restart = new KeyMapping("key.autoupgrade.restart", InputConstants.Type.KEYBOARD, unbound, category);
			event.register(openConfig);
			event.register(checkUpdates);
			event.register(restart);
			keysRegistered = true;
		}

		@SubscribeEvent
		public static void onClientTick(TickEvent.ClientTickEvent.Post event) {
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
				resolved = ModList.getMods().stream()
					.filter(info -> LOADER_NAME.equals(info.getModId()))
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

	@Mod.EventBusSubscriber(modid = MOD_ID)
	public static final class ServerEvents {
		private ServerEvents() {
		}

		@SubscribeEvent
		public static void onServerStarting(net.minecraftforge.event.server.ServerStartingEvent event) {
			net.minecraft.server.MinecraftServer server = event.getServer();
			if (!server.isDedicatedServer()) {
				return;
			}
			dev.sinecraft.autoupgrade.core.AutoUpgradeServerRuntime.start(dev.sinecraft.autoupgrade.core.GameContext.forCurrentInstance(
				server.getServerDirectory(), "forge", resolveLoaderVersion()));
		}

		@SubscribeEvent
		public static void onServerStopped(net.minecraftforge.event.server.ServerStoppedEvent event) {
			if (event.getServer().isDedicatedServer()) {
				dev.sinecraft.autoupgrade.core.AutoUpgradeServerRuntime.stop();
			}
		}

		private static String resolveLoaderVersion() {
			String resolved = "67.0.2";
			try {
				resolved = ModList.getMods().stream()
					.filter(info -> "forge".equals(info.getModId()))
					.map(info -> info.getVersion() == null ? null : info.getVersion().toString())
					.filter(version -> version != null && !version.isBlank())
					.findFirst()
					.orElse("67.0.2");
			} catch (RuntimeException | LinkageError ignored) {
			}
			return resolved;
		}
	}
}
