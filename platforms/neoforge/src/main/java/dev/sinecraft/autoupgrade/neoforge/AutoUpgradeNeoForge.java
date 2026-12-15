package dev.sinecraft.autoupgrade.neoforge;

import com.mojang.blaze3d.platform.InputConstants;
import dev.sinecraft.autoupgrade.client.ClientRuntime;
import dev.sinecraft.autoupgrade.client.ui.ConfigScreen;
import dev.sinecraft.autoupgrade.core.AutoUpgradeConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

@Mod(value = AutoUpgradeNeoForge.MOD_ID, dist = Dist.CLIENT)
@EventBusSubscriber(modid = AutoUpgradeNeoForge.MOD_ID, value = Dist.CLIENT)
public final class AutoUpgradeNeoForge {
	public static final String MOD_ID = AutoUpgradeConstants.MOD_ID;
	private static final String LOADER_NAME = AutoUpgradeConstants.LOADER_NEOFORGE;
	private static final String FALLBACK_LOADER_VERSION = "26.4.0.31-beta";

	private static KeyMapping openConfig;
	private static KeyMapping checkUpdates;
	private static KeyMapping restart;
	private static boolean keysRegistered;
	private static String loaderVersion;

	public AutoUpgradeNeoForge(ModContainer container) {
		container.registerExtensionPoint(IConfigScreenFactory.class, (modContainer, parent) -> new ConfigScreen(parent));
	}

	@SubscribeEvent
	static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
		if (keysRegistered) {
			return;
		}
		KeyMapping.Category category = new KeyMapping.Category(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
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
