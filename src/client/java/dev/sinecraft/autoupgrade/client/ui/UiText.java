package dev.sinecraft.autoupgrade.client.ui;

import dev.sinecraft.autoupgrade.core.OperationReport;
import dev.sinecraft.autoupgrade.core.PendingRestartItem;
import dev.sinecraft.autoupgrade.core.ReportItem;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class UiText {
	public static final int COLOR_WHITE = 0xFFFFFFFF;
	public static final int COLOR_GRAY = 0xFFB8B8B8;
	public static final int COLOR_DIM = 0xFF8C8C8C;
	public static final int COLOR_YELLOW = 0xFFFFFF80;
	public static final int COLOR_GREEN = 0xFF86EFAC;
	public static final int COLOR_RED = 0xFFFCA5A5;
	public static final int COLOR_CYAN = 0xFF93C5FD;

	private UiText() {
	}

	public static Component onOff(boolean value) {
		return Component.translatable(value ? "autoupgrade.value.on" : "autoupgrade.value.off");
	}

	public static MutableComponent optionLabel(String optionKey, boolean value) {
		return Component.translatable(optionKey).append(": ").append(onOff(value));
	}

	public static Component operation(String operation) {
		if (operation == null || operation.isBlank()) {
			return Component.translatable("autoupgrade.report.operation.unknown");
		}
		return Component.translatableWithFallback("autoupgrade.report.operation." + operation, operation);
	}

	public static Component reportStatus(String status) {
		if (status == null) {
			return Component.translatable("autoupgrade.report.status.unknown");
		}
		return Component.translatableWithFallback("autoupgrade.report.status." + status, status);
	}

	public static MutableComponent describe(ReportItem item) {
		MutableComponent line;
		boolean hasName = item.name != null && !item.name.isBlank();
		if (hasName) {
			line = Component.literal("• " + item.name);
		} else {
			line = Component.empty();
		}
		MutableComponent body = Component.empty();
		if (item.reasonKey != null) {
			body.append(item.detail != null && !item.detail.isBlank() ? Component.translatable(item.reasonKey, item.detail) : Component.translatable(item.reasonKey));
		} else if (item.detail != null && !item.detail.isBlank()) {
			body.append(Component.literal(item.detail));
		}
		if (hasName && !body.getString().isEmpty()) {
			line.append(" — ").append(body);
		} else if (!hasName) {
			line.append(body);
		}
		boolean hasNew = item.newVersion != null && !item.newVersion.isBlank();
		boolean hasOld = item.oldVersion != null && !item.oldVersion.isBlank();
		if (hasNew && !(hasOld && item.oldVersion.equals(item.newVersion))) {
			line.append(" (").append(hasOld ? item.oldVersion + " → " + item.newVersion : item.newVersion).append(")");
		}
		boolean hasModVersion = item.modVersion != null && !item.modVersion.isBlank();
		boolean modVersionChanged = hasModVersion && item.oldModVersion != null && !item.oldModVersion.isBlank() && !item.oldModVersion.equals(item.modVersion);
		if (hasModVersion && (modVersionChanged || !item.modVersion.equals(item.newVersion) || !item.modVersion.equals(item.version))) {
			line.append(" [mod ").append(modVersionChanged ? item.oldModVersion + " → " + item.modVersion : item.modVersion).append("]");
		}
		return line;
	}

	public static Component reportSummary(OperationReport report) {
		if (report == null) {
			return Component.translatable("autoupgrade.config.no_report");
		}
		return Component.translatable(
			"autoupgrade.config.last_report",
			operation(report.operation),
			report.updated.size() + report.installed.size(),
			report.upToDate.size(),
			report.noCompatible.size(),
			report.localIncompatible.size(),
			report.failed.size(),
			report.available.size()
		);
	}

	public static Component reportItemNames(List<ReportItem> items, int maxNames) {
		if (items == null || items.isEmpty()) {
			return Component.literal("");
		}
		List<String> names = new ArrayList<>();
		for (int i = 0; i < Math.min(maxNames, items.size()); i++) {
			String name = items.get(i).name;
			if (name != null && !name.isBlank()) {
				names.add(name);
			}
		}
		MutableComponent result = Component.literal(String.join(", ", names));
		int remaining = items.size() - Math.min(maxNames, items.size());
		if (remaining > 0) {
			result.append(" ").append(Component.translatable("autoupgrade.list.more", remaining));
		}
		return result;
	}

	public static Component pendingNames(List<PendingRestartItem> pending, int maxNames) {
		if (pending == null || pending.isEmpty()) {
			return Component.translatable("autoupgrade.config.pending_none");
		}
		List<String> names = new ArrayList<>();
		for (int i = 0; i < Math.min(maxNames, pending.size()); i++) {
			String name = pending.get(i).name;
			if (name != null && !name.isBlank()) {
				names.add(name);
			}
		}
		MutableComponent result = Component.literal(String.join(", ", names));
		int remaining = pending.size() - Math.min(maxNames, pending.size());
		if (remaining > 0) {
			result.append(" ").append(Component.translatable("autoupgrade.list.more", remaining));
		}
		return result;
	}

	public static int drawWrapped(GuiGraphicsExtractor graphics, Font font, Component text, int x, int y, int maxWidth, int color, int maxLines) {
		List<FormattedCharSequence> lines = font.split(text, Math.max(20, maxWidth));
		int count = Math.min(lines.size(), maxLines);
		int lineY = y;
		for (int i = 0; i < count; i++) {
			graphics.text(font, lines.get(i), x, lineY, color, true);
			lineY += font.lineHeight + 2;
		}
		return lineY;
	}

	public static void drawFitted(GuiGraphicsExtractor graphics, Font font, Component text, int x, int y, int maxWidth, int color) {
		String plain = text.getString();
		if (font.width(plain) > maxWidth) {
			String fitted = fit(font, plain, maxWidth);
			graphics.text(font, fitted, x, y, color, true);
		} else {
			graphics.text(font, text, x, y, color, true);
		}
	}

	public static String fit(Font font, String text, int maxWidth) {
		if (font.width(text) <= maxWidth) {
			return text;
		}
		String ellipsis = "...";
		int available = Math.max(0, maxWidth - font.width(ellipsis));
		return font.plainSubstrByWidth(text, available) + ellipsis;
	}

	public static String formatTimestamp(String iso) {
		if (iso == null || iso.isBlank()) {
			return "-";
		}
		try {
			java.time.Instant instant = java.time.Instant.parse(iso);
			return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
				.withZone(java.time.ZoneId.systemDefault())
				.format(instant);
		} catch (RuntimeException e) {
			return iso.length() > 19 ? iso.substring(0, 19) : iso;
		}
	}

	public static String formatSize(long bytes) {
		if (bytes >= 1024L * 1024L) {
			return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
		}
		if (bytes >= 1024L) {
			return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
		}
		return bytes + " B";
	}
}
