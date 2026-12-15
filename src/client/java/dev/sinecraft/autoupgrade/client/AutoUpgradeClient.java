package dev.sinecraft.autoupgrade.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.sinecraft.autoupgrade.core.AutoUpgradeConstants;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class AutoUpgradeClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		Keys.init();
	}

	public static void onClientTick(Minecraft minecraft) {
		ClientRuntime.initialize(minecraft, AutoUpgradeConstants.LOADER, AutoUpgradeConstants.LOADER_VERSION);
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
		net.minecraft.locale.Language current = net.minecraft.locale.Language.getInstance();
		if (current instanceof AutoUpgradeLanguage language) {
			current = language.delegate();
		}
		net.minecraft.locale.Language.inject(new AutoUpgradeLanguage(current, ModTranslations.load(languageCode)));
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
			KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("autoupgrade", "main"));
			int unbound = InputConstants.UNKNOWN.getValue();
			openConfig = new KeyMapping("key.autoupgrade.open_config", InputConstants.Type.KEYBOARD, unbound, category);
			checkUpdates = new KeyMapping("key.autoupgrade.check_updates", InputConstants.Type.KEYBOARD, unbound, category);
			restart = new KeyMapping("key.autoupgrade.restart", InputConstants.Type.KEYBOARD, unbound, category);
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
