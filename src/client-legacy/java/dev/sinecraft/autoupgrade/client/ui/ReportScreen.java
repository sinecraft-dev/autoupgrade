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

	private static final int SCROLLBAR_WIDTH = 4;
	private static final int SCROLLBAR_GAP = 4;

	private final Screen parent;
	private final OperationReport report;
	private final List<ReportLine> lines = new ArrayList<>();
	private int scrollLine;
	private int visibleLines = 1;
	private int textLeft;
	private int textWidth;
	private int textTop;
	private int contentBottom;
	private int footerY;
	private int scrollbarLeft;
	private boolean draggingScrollbar;

	public ReportScreen(Screen parent, OperationReport report) {
		super(Component.translatable("autoupgrade.report.title"));
		this.parent = parent;
		this.report = report;
	}

	@Override
	protected void init() {
		draggingScrollbar = false;
		textWidth = Math.min(420, Math.max(180, width - 40));
		textLeft = (width - textWidth) / 2;
		textTop = 40;
		footerY = height - 26;
		contentBottom = footerY - 6;
		visibleLines = Math.max(1, (contentBottom - textTop) / (font.lineHeight + 2));
		scrollbarLeft = textLeft + textWidth + SCROLLBAR_GAP;
		rebuildLines();
		clampScroll();
		addRenderableWidget(Button.builder(Component.translatable("autoupgrade.button.done"), button -> close())
			.bounds((width - 90) / 2, footerY, 90, 20)
			.build());
	}

	private void clampScroll() {
		int maxScroll = Math.max(0, lines.size() - visibleLines);
		scrollLine = Math.max(0, Math.min(scrollLine, maxScroll));
	}

	private int maxScroll() {
		return Math.max(0, lines.size() - visibleLines);
	}

	private boolean isScrollable() {
		return lines.size() > visibleLines;
	}

	private int trackHeight() {
		return visibleLines * (font.lineHeight + 2);
	}

	private void scrollBy(int delta) {
		if (delta == 0) {
			return;
		}
		scrollLine = Math.max(0, Math.min(scrollLine + delta, maxScroll()));
	}

	private boolean overScrollbar(double mouseX, double mouseY) {
		if (!isScrollable()) {
			return false;
		}
		int trackTop = textTop;
		int trackBottom = trackTop + trackHeight();
		return mouseX >= scrollbarLeft - 3 && mouseX <= scrollbarLeft + SCROLLBAR_WIDTH + 3
			&& mouseY >= trackTop && mouseY <= trackBottom;
	}

	private void scrollToMouse(double mouseY) {
		int trackTop = textTop;
		int track = Math.max(1, trackHeight());
		double ratio = (mouseY - trackTop) / track;
		ratio = Math.max(0.0, Math.min(1.0, ratio));
		scrollLine = (int) Math.round(ratio * maxScroll());
	}

	private boolean handleScroll(double mouseY, double scrollY) {
		if (isScrollable() && mouseY >= textTop && mouseY <= contentBottom) {
			int step = Math.max(1, (int) Math.round(scrollY * 3));
			int before = scrollLine;
			scrollBy(-step);
			return scrollLine != before;
		}
		return false;
	}

	public boolean mouseScrolled(double mouseX, double mouseY, double scrollY) {
		return handleScroll(mouseY, scrollY);
	}

	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		return handleScroll(mouseY, scrollY);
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
		int y = textTop;
		int end = Math.min(lines.size(), scrollLine + visibleLines);
		for (int i = scrollLine; i < end; i++) {
			ReportLine line = lines.get(i);
			if (line.sequence() != null) {
				graphics.drawString(font, line.sequence(), textLeft, y, line.color(), true);
			}
			y += font.lineHeight + 2;
		}
		if (isScrollable()) {
			int trackTop = textTop;
			int track = trackHeight();
			int barHeight = Math.max(16, track * visibleLines / lines.size());
			int barY = trackTop + (int) Math.round((track - barHeight) * (double) scrollLine / maxScroll());
			graphics.fill(scrollbarLeft, trackTop, scrollbarLeft + SCROLLBAR_WIDTH, trackTop + track, 0x40FFFFFF);
			graphics.fill(scrollbarLeft, barY, scrollbarLeft + SCROLLBAR_WIDTH, barY + barHeight, 0xFFB8B8B8);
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
