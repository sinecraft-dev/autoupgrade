package dev.sinecraft.autoupgrade.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.sinecraft.autoupgrade.core.AutoUpgradeConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.locale.Language;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class AutoUpgradeClient implements ClientModInitializer {
	private static final String CATEGORY = "key.category.autoupgrade.main";
	private static final String FALLBACK_LOADER_VERSION = "0.15.11";

	@Override
	public void onInitializeClient() {
		Keys.init();
	}

	public static void onClientTick(Minecraft minecraft) {
		ClientRuntime.initialize(minecraft, AutoUpgradeConstants.LOADER, loaderVersion());
		ClientRuntime.tick(minecraft);
		while (Keys.openConfig.consumeClick()) {
			ClientRuntime.openConfig(minecraft, null);
		}
		while (Keys.checkUpdates.consumeClick()) {
			ClientRuntime.startCheck(minecraft, false, false, true, null);
		}
		while (Keys.restart.consumeClick()) {
			ClientRuntime.openRestartConfirm(minecraft, null);
		}
	}

	public static KeyMapping[] appendKeyMappings(KeyMapping[] original) {
		return Keys.appendTo(original);
	}

	public static void installTranslations(String languageCode) {
		Language current = Language.getInstance();
		if (current instanceof AutoUpgradeLanguage language) {
			current = language.delegate();
		}
		Language.inject(new AutoUpgradeLanguage(current, ModTranslations.load(languageCode)));
	}

	private static String loaderVersion() {
		try {
			return FabricLoader.getInstance().getModContainer("fabricloader")
				.map(container -> container.getMetadata().getVersion().getFriendlyString())
				.filter(version -> version != null && !version.isBlank())
				.orElse(FALLBACK_LOADER_VERSION);
		} catch (RuntimeException | LinkageError e) {
			return FALLBACK_LOADER_VERSION;
		}
	}

	private static final class Keys {
		private static boolean initialized;
		private static KeyMapping openConfig;
		private static KeyMapping checkUpdates;
		private static KeyMapping restart;

		private static synchronized void init() {
			if (initialized) {
				return;
			}
			int unbound = InputConstants.UNKNOWN.getValue();
			openConfig = new KeyMapping("key.autoupgrade.open_config", InputConstants.Type.KEYSYM, unbound, CATEGORY);
			checkUpdates = new KeyMapping("key.autoupgrade.check_updates", InputConstants.Type.KEYSYM, unbound, CATEGORY);
			restart = new KeyMapping("key.autoupgrade.restart", InputConstants.Type.KEYSYM, unbound, CATEGORY);
			initialized = true;
		}

		private static KeyMapping[] appendTo(KeyMapping[] original) {
			init();
			List<KeyMapping> merged = new ArrayList<>();
			if (original != null) {
				Collections.addAll(merged, original);
			}
			for (KeyMapping mapping : List.of(openConfig, checkUpdates, restart)) {
				if (!merged.contains(mapping)) {
					merged.add(mapping);
				}
			}
			return merged.toArray(new KeyMapping[0]);
		}
	}
}
