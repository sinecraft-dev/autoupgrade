package dev.sinecraft.autoupgrade.client.ui;

import dev.sinecraft.autoupgrade.client.ClientRuntime;
import dev.sinecraft.autoupgrade.core.AutoUpgradeConfig;
import dev.sinecraft.autoupgrade.core.StateData;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.function.BiConsumer;
import java.util.function.Predicate;

public final class ConfigScreen extends Screen {
	private final Screen parent;
	private Button startupButton;
	private Button autoDownloadButton;
	private Button channelButton;
	private Button includePacksButton;
	private Button backupButton;
	private Button autoInstallButton;
	private Button githubButton;
	private Button curseForgeButton;
	private Button bundlesButton;
	private Button checkButton;
	private Button updateButton;
	private Button syncButton;
	private Button reportButton;
	private Button restartButton;
	private int panelLeft;
	private int panelWidth;
	private int statusTop;
	private int footerY;

	public ConfigScreen(Screen parent) {
		super(Component.translatable("autoupgrade.config.title"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		panelWidth = Math.min(310, Math.max(220, width - 16));
		panelLeft = (width - panelWidth) / 2;
		int gap = 4;
		int columnWidth = (panelWidth - gap) / 2;
		int rightX = panelLeft + columnWidth + gap;
		int top = Math.max(26, Math.min(34, height / 8));
		int rowStep = 24;

		startupButton = addToggle(panelLeft, top, columnWidth, "autoupgrade.option.startup_check",
			config -> config.autoCheckOnStartup, (config, value) -> config.autoCheckOnStartup = value);
		autoDownloadButton = addToggle(rightX, top, columnWidth, "autoupgrade.option.auto_download",
			config -> config.autoDownload, (config, value) -> config.autoDownload = value);
		includePacksButton = addToggle(panelLeft, top + rowStep, columnWidth, "autoupgrade.option.include_packs",
			config -> config.includeResourcePacksAndShaders, (config, value) -> config.includeResourcePacksAndShaders = value);
		backupButton = addToggle(rightX, top + rowStep, columnWidth, "autoupgrade.option.backup",
			config -> config.backupOldFiles, (config, value) -> config.backupOldFiles = value);
		autoInstallButton = addToggle(panelLeft, top + rowStep * 2, columnWidth, "autoupgrade.option.auto_install_dependencies",
			config -> config.autoInstallRequiredDependencies, (config, value) -> config.autoInstallRequiredDependencies = value);
		githubButton = addToggle(panelLeft, top + rowStep * 3, columnWidth, "autoupgrade.option.github_source",
			config -> config.enableGitHubSource, (config, value) -> config.enableGitHubSource = value);
		curseForgeButton = addToggle(rightX, top + rowStep * 3, columnWidth, "autoupgrade.option.curseforge_source",
			config -> config.enableCurseForgeSource, (config, value) -> config.enableCurseForgeSource = value);

		channelButton = addRenderableWidget(Button.builder(Component.empty(), button -> {
			AutoUpgradeConfig config = ClientRuntime.config();
			config.updateChannel = config.updateChannel == dev.sinecraft.autoupgrade.core.UpdateChannel.RELEASE
				? dev.sinecraft.autoupgrade.core.UpdateChannel.BETA
				: dev.sinecraft.autoupgrade.core.UpdateChannel.RELEASE;
			ClientRuntime.saveConfig();
			updateLabels();
		}).bounds(rightX, top + rowStep * 2, columnWidth, 20).build());

		checkButton = addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.check"), button ->
			ClientRuntime.startCheck(minecraft, false, false, true, this)).bounds(panelLeft, top + rowStep * 4, columnWidth, 20).build());
		updateButton = addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.update_now"), button ->
			ClientRuntime.startCheck(minecraft, false, true, true, this)).bounds(rightX, top + rowStep * 4, columnWidth, 20).build());
		syncButton = addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.server_sync"), button ->
			ClientRuntime.startServerSyncCheck(minecraft, this)).bounds(panelLeft, top + rowStep * 5, panelWidth, 20).build());

		statusTop = top + rowStep * 6 + 4;
		footerY = height - 26;
		int footerGap = 4;
		int footerWidth = (panelWidth - footerGap * 3) / 4;
		bundlesButton = addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.bundles"), button -> {
			if (minecraft != null) {
				minecraft.setScreen(new BundleScreen(this));
			}
		}).bounds(panelLeft, footerY, footerWidth, 20).build());
		reportButton = addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.report"), button -> {
			if (minecraft != null) {
				minecraft.setScreen(new ReportScreen(this, ClientRuntime.state().lastReport));
			}
		}).bounds(panelLeft + footerWidth + footerGap, footerY, footerWidth, 20).build());
		restartButton = addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.restart"), button ->
			ClientRuntime.openRestartConfirm(minecraft, this)).bounds(panelLeft + (footerWidth + footerGap) * 2, footerY, footerWidth, 20).build());
		addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.done"), button -> close())
			.bounds(panelLeft + (footerWidth + footerGap) * 3, footerY, footerWidth, 20).build());
		updateLabels();
	}

	private Button addToggle(int x, int y, int buttonWidth, String labelKey, Predicate<AutoUpgradeConfig> getter, BiConsumer<AutoUpgradeConfig, Boolean> setter) {
		return addRenderableWidget(Button.builder(Component.empty(), button -> {
			AutoUpgradeConfig config = ClientRuntime.config();
			setter.accept(config, !getter.test(config));
			ClientRuntime.saveConfig();
			updateLabels();
		}).bounds(x, y, buttonWidth, 20).build());
	}

	private void updateLabels() {
		AutoUpgradeConfig config = ClientRuntime.config();
		if (config == null) {
			return;
		}
		startupButton.setMessage(UiText.optionLabel("autoupgrade.option.startup_check", config.autoCheckOnStartup));
		autoDownloadButton.setMessage(UiText.optionLabel("autoupgrade.option.auto_download", config.autoDownload));
		includePacksButton.setMessage(UiText.optionLabel("autoupgrade.option.include_packs", config.includeResourcePacksAndShaders));
		backupButton.setMessage(UiText.optionLabel("autoupgrade.option.backup", config.backupOldFiles));
		autoInstallButton.setMessage(UiText.optionLabel("autoupgrade.option.auto_install_dependencies", config.autoInstallRequiredDependencies));
		githubButton.setMessage(UiText.optionLabel("autoupgrade.option.github_source", config.enableGitHubSource));
		curseForgeButton.setMessage(UiText.optionLabel("autoupgrade.option.curseforge_source", config.enableCurseForgeSource));
		channelButton.setMessage(Component.translatable("autoupgrade.option.channel")
			.append(": ")
			.append(Component.translatable(config.updateChannel.translationKey())));
	}

	@Override
	public void tick() {
		super.tick();
		boolean busy = ClientRuntime.isBusy();
		checkButton.active = !busy;
		updateButton.active = !busy;
		syncButton.active = !busy;
		restartButton.active = !ClientRuntime.isRestartInProgress();
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		graphics.drawCenteredString(font, title, width / 2, 8, UiText.COLOR_WHITE);
		int y = statusTop;
		int availableBottom = footerY - 4;
		y = UiText.drawWrapped(graphics, font, ClientRuntime.statusMessage(), panelLeft, y, panelWidth, UiText.COLOR_CYAN, 2);
		StateData state = ClientRuntime.state();
		Component pending = state.pendingRestart.isEmpty()
			? Component.translatable("autoupgrade.config.pending_none")
			: Component.translatable("autoupgrade.config.pending", UiText.pendingNames(state.pendingRestart, 4));
		if (y + font.lineHeight <= availableBottom) {
			y = UiText.drawWrapped(graphics, font, pending, panelLeft, y, panelWidth, state.pendingRestart.isEmpty() ? UiText.COLOR_GRAY : UiText.COLOR_YELLOW, 2);
		}
		if (y + font.lineHeight <= availableBottom) {
			y = UiText.drawWrapped(graphics, font, UiText.reportSummary(state.lastReport), panelLeft, y, panelWidth, UiText.COLOR_GRAY, 3);
		}
		if (y + font.lineHeight <= availableBottom) {
			Component paths = Component.translatable("autoupgrade.config.paths", "autoupgrade/bundles", "config/autoupgrade.json");
			UiText.drawWrapped(graphics, font, paths, panelLeft, y, panelWidth, UiText.COLOR_DIM, 2);
		}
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

