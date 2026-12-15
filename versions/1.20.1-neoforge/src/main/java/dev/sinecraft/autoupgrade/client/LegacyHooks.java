package dev.sinecraft.autoupgrade.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;

public final class LegacyHooks {
	private LegacyHooks() {
	}

	public static void disconnectToTitle(Minecraft minecraft) {
		if (minecraft.level != null) {
			minecraft.level.disconnect();
		}
		minecraft.clearLevel(new TitleScreen());
	}

	public static void toast(Minecraft minecraft, Component title, Component message) {
		SystemToast.add(minecraft.getToasts(), SystemToast.SystemToastIds.PERIODIC_NOTIFICATION, title, message);
	}

	public static void chat(Minecraft minecraft, Component message) {
		minecraft.gui.getChat().addMessage(message);
	}
}

