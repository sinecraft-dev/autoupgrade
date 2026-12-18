package dev.sinecraft.autoupgrade.neoforge;

import com.mojang.blaze3d.platform.InputConstants;
import dev.sinecraft.autoupgrade.client.ClientRuntime;
import dev.sinecraft.autoupgrade.client.ui.ConfigScreen;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

@EventBusSubscriber(modid = AutoUpgradeNeoForge.MOD_ID, value = Dist.CLIENT)
public final class AutoUpgradeNeoForgeClient {
	private static KeyMapping openConfig;
	private static KeyMapping checkUpdates;
	private static KeyMapping restart;
	private static boolean keysRegistered;
	private static String loaderVersion;

	private AutoUpgradeNeoForgeClient() {
	}

	static void register(ModContainer container) {
		container.registerExtensionPoint(IConfigScreenFactory.class, (modContainer, parent) -> new ConfigScreen(parent));
	}

	@SubscribeEvent
	static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
		if (keysRegistered) {
			return;
		}
		KeyMapping.Category category = new KeyMapping.Category(Identifier.fromNamespaceAndPath(AutoUpgradeNeoForge.MOD_ID, "main"));
		event.registerCategory(category);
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
	static void onClientTick(ClientTickEvent.Post event) {
		Minecraft minecraft = Minecraft.getInstance();
		ClientRuntime.initialize(minecraft, AutoUpgradeNeoForge.LOADER_NAME, resolveLoaderVersion());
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
		if (loaderVersion == null) {
			loaderVersion = AutoUpgradeNeoForge.resolveLoaderVersion();
		}
		return loaderVersion;
	}
}
