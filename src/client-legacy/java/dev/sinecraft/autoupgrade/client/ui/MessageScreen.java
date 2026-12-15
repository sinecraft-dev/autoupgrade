package dev.sinecraft.autoupgrade.client.ui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class MessageScreen extends Screen {
	private final Screen parent;
	private final Component message;
	private int textWidth;

	public MessageScreen(Screen parent, Component title, Component message) {
		super(title);
		this.parent = parent;
		this.message = message;
	}

	@Override
	protected void init() {
		this.textWidth = Math.min(420, Math.max(180, width - 48));
		int doneWidth = 120;
		addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.done"), button -> close())
			.bounds((width - doneWidth) / 2, height - 32, doneWidth, 20)
			.build());
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		graphics.drawCenteredString(font, title, width / 2, Math.max(18, height / 6), UiText.COLOR_WHITE);
		UiText.drawWrapped(graphics, font, message, (width - textWidth) / 2, Math.max(48, height / 6 + 28), textWidth, UiText.COLOR_GRAY, 10);
		super.render(graphics, mouseX, mouseY, partialTick);
	}

	private void close() {
		if (minecraft != null) {
			minecraft.setScreen(parent);
		}
	}

	@Override
	public void onClose() {
		close();
	}
}

