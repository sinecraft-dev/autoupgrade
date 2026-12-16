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
	private static final int ROW_HEIGHT = 26;
	private static final int SCROLLBAR_WIDTH = 4;
	private static final int SCROLLBAR_GAP = 4;
	private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

	private record BundleRow(Path path, String name, long size, long modifiedMillis) {
	}

	private final Screen parent;
	private final List<BundleRow> bundles = new ArrayList<>();
	private final List<Button> rowButtons = new ArrayList<>();
	private int scrollRow;
	private int visibleRows = 1;
	private int panelLeft;
	private int panelWidth;
	private int rowStartY;
	private int rowBottom;
	private int pathY;
	private int footerY;
	private int scrollbarLeft;
	private boolean draggingScrollbar;
	private Button exportButton;
	private Button pathImportButton;
	private EditBox pathInput;
	private String localMessageKey;
	private long seenRevision = -1;

	public BundleScreen(Screen parent) {
		super(Component.translatable("autoupgrade.bundles.title"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		draggingScrollbar = false;
		panelWidth = Math.min(326, Math.max(200, width - 32));
		panelLeft = (width - panelWidth) / 2;
		rowStartY = 72;
		footerY = height - 26;
		pathY = footerY - 24;
		rowBottom = pathY - 6;
		visibleRows = Math.max(1, (rowBottom - rowStartY) / ROW_HEIGHT);
		scrollbarLeft = panelLeft + panelWidth + SCROLLBAR_GAP;
		reloadBundles();
		clampScroll();
		rowButtons.clear();

		int exportWidth = Math.min(220, panelWidth);
		exportButton = addRenderableWidget(Button.builder(Component.translatable("autoupgrade.bundle.export"), button -> ClientRuntime.startExport(minecraft))
			.bounds((width - exportWidth) / 2, 32, exportWidth, 20).build());

		rebuildRowButtons();

		int inputWidth = panelWidth - 92;
		pathInput = new EditBox(font, panelLeft, pathY, inputWidth, 20, Component.translatable("autoupgrade.bundle.path_hint"));
		pathInput.setMaxLength(512);
		pathInput.setHint(Component.translatable("autoupgrade.bundle.path_hint"));
		addRenderableWidget(pathInput);
		pathImportButton = addRenderableWidget(Button.builder(Component.translatable("autoupgrade.bundle.import_path"), button -> importFromPath())
			.bounds(panelLeft + panelWidth - 88, pathY, 88, 20).build());

		addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.done"), button -> close())
			.bounds((width - 120) / 2, footerY, 120, 20).build());
		seenRevision = ClientRuntime.revision();
		updateButtons();
	}

	private void rebuildRowButtons() {
		for (Button button : rowButtons) {
			removeWidget(button);
		}
		rowButtons.clear();
		for (int row = 0; row < visibleRows; row++) {
			int index = scrollRow + row;
			if (index >= bundles.size()) {
				break;
			}
			final Path bundlePath = bundles.get(index).path();
			int y = rowStartY + row * ROW_HEIGHT;
			Button importButton = addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.import"), button -> openConfirmImport(bundlePath))
				.bounds(panelLeft + panelWidth - 84, y, 84, 20).build());
			rowButtons.add(importButton);
		}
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

	private int maxScroll() {
		return Math.max(0, bundles.size() - visibleRows);
	}

	private boolean isScrollable() {
		return bundles.size() > visibleRows;
	}

	private void clampScroll() {
		scrollRow = Math.max(0, Math.min(scrollRow, maxScroll()));
	}

	private int trackHeight() {
		return visibleRows * ROW_HEIGHT;
	}

	private void scrollBy(int delta) {
		int next = Math.max(0, Math.min(scrollRow + delta, maxScroll()));
		if (next != scrollRow) {
			scrollRow = next;
			rebuildRowButtons();
		}
	}

	private boolean overScrollbar(double mouseX, double mouseY) {
		if (!isScrollable()) {
			return false;
		}
		int trackTop = rowStartY;
		int trackBottom = trackTop + trackHeight();
		return mouseX >= scrollbarLeft - 3 && mouseX <= scrollbarLeft + SCROLLBAR_WIDTH + 3
			&& mouseY >= trackTop && mouseY <= trackBottom;
	}

	private void scrollToMouse(double mouseY) {
		int track = Math.max(1, trackHeight());
		double ratio = (mouseY - rowStartY) / track;
		ratio = Math.max(0.0, Math.min(1.0, ratio));
		int next = (int) Math.round(ratio * maxScroll());
		if (next != scrollRow) {
			scrollRow = next;
			rebuildRowButtons();
		}
	}

	private boolean handleScroll(double scrollY) {
		if (!isScrollable()) {
			return false;
		}
		int before = scrollRow;
		int step = Math.max(1, (int) Math.round(scrollY * 3));
		scrollBy(-step);
		return scrollRow != before;
	}

	public boolean mouseScrolled(double mouseX, double mouseY, double scrollY) {
		return handleScroll(scrollY);
	}

	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		return handleScroll(scrollY);
	}

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (button == 0 && overScrollbar(mouseX, mouseY)) {
			draggingScrollbar = true;
			scrollToMouse(mouseY);
			return true;
		}
		return super.mouseClicked(mouseX, mouseY, button);
	}

	@Override
	public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
		if (draggingScrollbar) {
			scrollToMouse(mouseY);
			return true;
		}
		return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
	}

	@Override
	public boolean mouseReleased(double mouseX, double mouseY, int button) {
		if (draggingScrollbar) {
			draggingScrollbar = false;
			return true;
		}
		return super.mouseReleased(mouseX, mouseY, button);
	}

	@Override
	public void tick() {
		super.tick();
		updateButtons();
		long revision = ClientRuntime.revision();
		if (revision != seenRevision) {
			int previousCount = bundles.size();
			int previousScroll = scrollRow;
			String previousText = pathInput == null ? "" : pathInput.getValue();
			reloadBundles();
			clampScroll();
			seenRevision = revision;
			if (bundles.size() != previousCount || scrollRow != previousScroll) {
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
			int end = Math.min(bundles.size(), scrollRow + visibleRows);
			for (int index = scrollRow; index < end; index++) {
				int row = index - scrollRow;
				BundleRow bundle = bundles.get(index);
				int y = rowStartY + row * ROW_HEIGHT;
				UiText.drawFitted(graphics, font, Component.literal(bundle.name()), panelLeft, y, textWidth, UiText.COLOR_WHITE);
				Component meta = Component.translatable("autoupgrade.bundle.row_meta", UiText.formatSize(bundle.size()), DATE_FORMAT.format(Instant.ofEpochMilli(bundle.modifiedMillis())));
				UiText.drawFitted(graphics, font, meta, panelLeft, y + 11, textWidth, UiText.COLOR_DIM);
			}
			if (isScrollable()) {
				int trackTop = rowStartY;
				int track = trackHeight();
				int barHeight = Math.max(16, track * visibleRows / bundles.size());
				int barY = trackTop + (int) Math.round((track - barHeight) * (double) scrollRow / maxScroll());
				graphics.fill(scrollbarLeft, trackTop, scrollbarLeft + SCROLLBAR_WIDTH, trackTop + track, 0x40FFFFFF);
				graphics.fill(scrollbarLeft, barY, scrollbarLeft + SCROLLBAR_WIDTH, barY + barHeight, 0xFFB8B8B8);
			}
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
