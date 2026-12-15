package dev.sinecraft.autoupgrade.client.ui;

import dev.sinecraft.autoupgrade.core.OperationReport;
import dev.sinecraft.autoupgrade.core.ReportItem;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;

public final class ReportScreen extends Screen {
	private record ReportLine(FormattedCharSequence sequence, int color) {
	}

	private record Section(String titleKey, List<ReportItem> items, int color) {
	}

	private final Screen parent;
	private final OperationReport report;
	private final List<ReportLine> lines = new ArrayList<>();
	private int page;
	private int pageCount = 1;
	private int linesPerPage = 1;
	private int textLeft;
	private int textWidth;
	private int textTop;
	private int footerY;
	private Button previousButton;
	private Button nextButton;

	public ReportScreen(Screen parent, OperationReport report) {
		super(Component.translatable("autoupgrade.report.title"));
		this.parent = parent;
		this.report = report;
	}

	@Override
	protected void init() {
		textWidth = Math.min(440, Math.max(180, width - 28));
		textLeft = (width - textWidth) / 2;
		textTop = 40;
		footerY = height - 26;
		linesPerPage = Math.max(1, (footerY - textTop - 6) / (font.lineHeight + 2));
		rebuildLines();
		pageCount = Math.max(1, (lines.size() + linesPerPage - 1) / linesPerPage);
		page = Math.max(0, Math.min(page, pageCount - 1));

		previousButton = addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.previous"), button -> {
			if (page > 0) {
				page--;
				updateButtons();
			}
		}).bounds(8, footerY, 70, 20).build());
		nextButton = addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.next"), button -> {
			if (page + 1 < pageCount) {
				page++;
				updateButtons();
			}
		}).bounds(width - 78, footerY, 70, 20).build());
		addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.done"), button -> close())
			.bounds((width - 90) / 2, footerY, 90, 20)
			.build());
		updateButtons();
	}

	private void updateButtons() {
		if (previousButton != null) {
			previousButton.active = page > 0;
		}
		if (nextButton != null) {
			nextButton.active = page + 1 < pageCount;
		}
	}

	private void rebuildLines() {
		lines.clear();
		if (report == null) {
			addWrapped(Component.translatable("autoupgrade.report.none"), UiText.COLOR_GRAY);
			return;
		}
		addWrapped(Component.translatable(
			"autoupgrade.report.meta",
			UiText.operation(report.operation),
			UiText.reportStatus(report.status),
			UiText.formatTimestamp(report.finishedAt)
		), UiText.COLOR_GRAY);
		if (report.bundleName != null && !report.bundleName.isBlank()) {
			addWrapped(Component.translatable("autoupgrade.report.target", report.bundleName), UiText.COLOR_GRAY);
		}
		addSection("autoupgrade.report.section.updated", report.updated, UiText.COLOR_GREEN);
		addSection("autoupgrade.report.section.new_dependencies", report.newDependencies, UiText.COLOR_GREEN);
		addSection("autoupgrade.report.section.up_to_date", report.upToDate, UiText.COLOR_WHITE);
		addSection("autoupgrade.report.section.installed", report.installed, UiText.COLOR_GREEN);
		addSection("autoupgrade.report.section.available", report.available, UiText.COLOR_YELLOW);
		addSection("autoupgrade.report.section.no_compatible", report.noCompatible, UiText.COLOR_YELLOW);
		addSection("autoupgrade.report.section.dependency_skipped", report.dependencySkipped, UiText.COLOR_YELLOW);
		addSection("autoupgrade.report.section.local_incompatible", report.localIncompatible, UiText.COLOR_YELLOW);
		addSection("autoupgrade.report.section.failed", report.failed, UiText.COLOR_RED);
		addSection("autoupgrade.report.section.restart_required", report.restartRequired, UiText.COLOR_CYAN);
		addSection("autoupgrade.report.section.notes", report.notes, UiText.COLOR_DIM);
	}

	private void addSection(String titleKey, List<ReportItem> items, int color) {
		lines.add(new ReportLine(null, 0));
		addWrapped(Component.translatable(titleKey).append(" (" + items.size() + ")"), color);
		if (items.isEmpty()) {
			addWrapped(Component.literal("  ").append(Component.translatable("autoupgrade.report.none")), UiText.COLOR_DIM);
			return;
		}
		for (ReportItem item : items) {
			addWrapped(Component.literal("  ").append(UiText.describe(item)), color);
		}
	}

	private void addWrapped(Component text, int color) {
		for (FormattedCharSequence sequence : font.split(text, textWidth)) {
			lines.add(new ReportLine(sequence, color));
		}
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		graphics.drawCenteredString(font, title, width / 2, 10, UiText.COLOR_WHITE);
		graphics.drawCenteredString(font, Component.translatable("autoupgrade.report.page", page + 1, pageCount), width / 2, 25, UiText.COLOR_GRAY);
		int y = textTop;
		int start = page * linesPerPage;
		int end = Math.min(lines.size(), start + linesPerPage);
		for (int i = start; i < end; i++) {
			ReportLine line = lines.get(i);
			if (line.sequence() != null) {
				graphics.drawString(font, line.sequence(), textLeft, y, line.color(), true);
			}
			y += font.lineHeight + 2;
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

