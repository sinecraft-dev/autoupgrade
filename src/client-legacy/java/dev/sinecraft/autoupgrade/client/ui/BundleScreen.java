package dev.sinecraft.autoupgrade.client.ui;

import dev.sinecraft.autoupgrade.client.ClientRuntime;
import dev.sinecraft.autoupgrade.core.GameContext;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

public final class BundleScreen extends Screen {
	private static final int PAGE_SIZE = 3;
	private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

	private record BundleRow(Path path, String name, long size, long modifiedMillis) {
	}

	private final Screen parent;
	private final List<BundleRow> bundles = new ArrayList<>();
	private final List<Button> rowButtons = new ArrayList<>();
	private int page;
	private int panelLeft;
	private int panelWidth;
	private int rowStartY;
	private int footerY;
	private Button exportButton;
	private Button pathImportButton;
	private Button previousButton;
	private Button nextButton;
	private EditBox pathInput;
	private String localMessageKey;
	private long seenRevision = -1;

	public BundleScreen(Screen parent) {
		super(Component.translatable("autoupgrade.bundles.title"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		panelWidth = Math.min(340, Math.max(220, width - 16));
		panelLeft = (width - panelWidth) / 2;
		rowStartY = 72;
		footerY = height - 26;
		reloadBundles();
		clampPage();
		rowButtons.clear();

		int exportWidth = Math.min(220, panelWidth);
		exportButton = addRenderableWidget(Button.builder(Component.translatable("autoupgrade.bundle.export"), button -> ClientRuntime.startExport(minecraft))
			.bounds((width - exportWidth) / 2, 32, exportWidth, 20).build());

		for (int row = 0; row < PAGE_SIZE; row++) {
			int index = page * PAGE_SIZE + row;
			if (index >= bundles.size()) {
				break;
			}
			final Path bundlePath = bundles.get(index).path();
			int y = rowStartY + row * 26;
			Button importButton = addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.import"), button -> openConfirmImport(bundlePath))
				.bounds(panelLeft + panelWidth - 84, y, 84, 20).build());
			rowButtons.add(importButton);
		}

		previousButton = addRenderableWidget(Button.builder(Component.literal("<"), button -> {
			if (page > 0) {
				page--;
				rebuildWidgets();
			}
		}).bounds(panelLeft, 148, 24, 18).build());
		nextButton = addRenderableWidget(Button.builder(Component.literal(">"), button -> {
			if (page + 1 < pageCount()) {
				page++;
				rebuildWidgets();
			}
		}).bounds(panelLeft + panelWidth - 24, 148, 24, 18).build());
		previousButton.active = page > 0;
		nextButton.active = page + 1 < pageCount();

		int inputWidth = panelWidth - 92;
		pathInput = new EditBox(font, panelLeft, 174, inputWidth, 20, Component.translatable("autoupgrade.bundle.path_hint"));
		pathInput.setMaxLength(512);
		pathInput.setHint(Component.translatable("autoupgrade.bundle.path_hint"));
		addRenderableWidget(pathInput);
		pathImportButton = addRenderableWidget(Button.builder(Component.translatable("autoupgrade.bundle.import_path"), button -> importFromPath())
			.bounds(panelLeft + panelWidth - 88, 174, 88, 20).build());

		addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.done"), button -> close())
			.bounds((width - 120) / 2, footerY, 120, 20).build());
		seenRevision = ClientRuntime.revision();
		updateButtons();
	}

	private void reloadBundles() {
		bundles.clear();
		GameContext context = ClientRuntime.context();
		if (context == null) {
			return;
		}
		Path directory = context.bundlesDir();
		if (!Files.isDirectory(directory)) {
			return;
		}
		try (Stream<Path> list = Files.list(directory)) {
			list.filter(Files::isRegularFile)
				.filter(path -> !Files.isSymbolicLink(path))
				.filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip"))
				.sorted(Comparator.comparingLong(this::modifiedMillis).reversed().thenComparing(path -> path.getFileName().toString()))
				.forEach(path -> {
					try {
						bundles.add(new BundleRow(path, path.getFileName().toString(), Files.size(path), modifiedMillis(path)));
					} catch (IOException ignored) {
					}
				});
		} catch (IOException ignored) {
		}
	}

	private long modifiedMillis(Path path) {
		try {
			return Files.getLastModifiedTime(path).toMillis();
		} catch (IOException e) {
			return 0L;
		}
	}

	private int pageCount() {
		return Math.max(1, (bundles.size() + PAGE_SIZE - 1) / PAGE_SIZE);
	}

	private void clampPage() {
		page = Math.max(0, Math.min(page, pageCount() - 1));
	}

	@Override
	public void tick() {
		super.tick();
		updateButtons();
		long revision = ClientRuntime.revision();
		if (revision != seenRevision) {
			int previousCount = bundles.size();
			int previousPage = page;
			String previousText = pathInput == null ? "" : pathInput.getValue();
			reloadBundles();
			clampPage();
			seenRevision = revision;
			if (bundles.size() != previousCount || page != previousPage) {
				rebuildWidgets();
				if (pathInput != null) {
					pathInput.setValue(previousText);
				}
			}
		}
	}

	private void updateButtons() {
		boolean busy = ClientRuntime.isBusy();
		if (exportButton != null) {
			exportButton.active = !busy;
		}
		if (pathImportButton != null) {
			pathImportButton.active = !busy;
		}
		for (Button rowButton : rowButtons) {
			rowButton.active = !busy;
		}
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		graphics.drawCenteredString(font, title, width / 2, 8, UiText.COLOR_WHITE);
		Component status = localMessageKey != null ? Component.translatable(localMessageKey) : ClientRuntime.statusMessage();
		UiText.drawFitted(graphics, font, status, panelLeft, 21, panelWidth, localMessageKey != null ? UiText.COLOR_RED : UiText.COLOR_GRAY);
		UiText.drawFitted(graphics, font, Component.translatable("autoupgrade.bundle.list_heading", "autoupgrade/bundles"), panelLeft, 58, panelWidth, UiText.COLOR_GRAY);

		if (bundles.isEmpty()) {
			UiText.drawFitted(graphics, font, Component.translatable("autoupgrade.bundle.empty"), panelLeft, rowStartY + 2, panelWidth, UiText.COLOR_DIM);
		} else {
			int textWidth = panelWidth - 90;
			for (int row = 0; row < PAGE_SIZE; row++) {
				int index = page * PAGE_SIZE + row;
				if (index >= bundles.size()) {
					break;
				}
				BundleRow bundle = bundles.get(index);
				int y = rowStartY + row * 26;
				UiText.drawFitted(graphics, font, Component.literal(bundle.name()), panelLeft, y, textWidth, UiText.COLOR_WHITE);
				Component meta = Component.translatable("autoupgrade.bundle.row_meta", UiText.formatSize(bundle.size()), DATE_FORMAT.format(Instant.ofEpochMilli(bundle.modifiedMillis())));
				UiText.drawFitted(graphics, font, meta, panelLeft, y + 11, textWidth, UiText.COLOR_DIM);
			}
			graphics.drawCenteredString(font, Component.translatable("autoupgrade.bundle.page", page + 1, pageCount()), width / 2, 153, UiText.COLOR_GRAY);
		}
		super.render(graphics, mouseX, mouseY, partialTick);
	}

	private void importFromPath() {
		localMessageKey = null;
		String raw = pathInput == null ? "" : pathInput.getValue().trim();
		if (raw.isEmpty()) {
			localMessageKey = "autoupgrade.bundle.error.empty_path";
			return;
		}
		Path input;
		try {
			input = Path.of(raw);
			if (!input.isAbsolute()) {
				input = ClientRuntime.context().gameDir().resolve(input);
			}
			input = input.normalize();
		} catch (InvalidPathException e) {
			localMessageKey = "autoupgrade.bundle.error.invalid_path";
			return;
		}
		if (!Files.isRegularFile(input)) {
			localMessageKey = "autoupgrade.bundle.error.not_found";
			return;
		}
		if (!input.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip")) {
			localMessageKey = "autoupgrade.bundle.error.not_zip";
			return;
		}
		openConfirmImport(input);
	}

	private void openConfirmImport(Path bundlePath) {
		final BundleScreen self = this;
		Component message = Component.translatable("autoupgrade.bundle.confirm_message", bundlePath.getFileName().toString(), ClientRuntime.context() == null ? "104.0" : ClientRuntime.context().resourceFormatLabel());
		minecraft.setScreen(new ConfirmScreen(
			confirmed -> {
				if (confirmed) {
					ClientRuntime.startImport(minecraft, bundlePath, new ConfigScreen(parent));
				}
				minecraft.setScreen(self);
			},
			Component.translatable("autoupgrade.bundle.confirm_title"),
			message,
			Component.translatable("autoupgrade.button.import"),
			Component.translatable("autoupgrade.button.cancel")
		));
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


