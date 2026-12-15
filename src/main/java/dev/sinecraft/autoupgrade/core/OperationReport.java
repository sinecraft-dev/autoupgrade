package dev.sinecraft.autoupgrade.core;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class OperationReport {
	public static final String STATUS_SUCCESS = "success";
	public static final String STATUS_PARTIAL = "partial";
	public static final String STATUS_FAILED = "failed";

	public int schema = 1;
	public String operation;
	public String startedAt;
	public String finishedAt;
	public String status = STATUS_SUCCESS;
	public String bundleName;
	public List<ReportItem> updated = new ArrayList<>();
	public List<ReportItem> upToDate = new ArrayList<>();
	public List<ReportItem> installed = new ArrayList<>();
	public List<ReportItem> available = new ArrayList<>();
	public List<ReportItem> noCompatible = new ArrayList<>();
	public List<ReportItem> localIncompatible = new ArrayList<>();
	public List<ReportItem> failed = new ArrayList<>();
	public List<ReportItem> newDependencies = new ArrayList<>();
	public List<ReportItem> dependencySkipped = new ArrayList<>();
	public List<ReportItem> restartRequired = new ArrayList<>();
	public List<ReportItem> notes = new ArrayList<>();

	public static OperationReport create(String operation, Instant startedAt) {
		OperationReport report = new OperationReport();
		report.operation = operation;
		report.startedAt = startedAt.toString();
		return report;
	}

	public OperationReport finish(Instant finishedAt) {
		this.finishedAt = finishedAt.toString();
		if (failed.isEmpty()) {
			status = STATUS_SUCCESS;
		} else if (!updated.isEmpty() || !installed.isEmpty() || !upToDate.isEmpty() || !available.isEmpty()) {
			status = STATUS_PARTIAL;
		} else {
			status = STATUS_FAILED;
		}
		return this;
	}

	public boolean hasPendingRestart() {
		return !restartRequired.isEmpty();
	}

	public int changeCount() {
		return updated.size() + installed.size() + available.size();
	}

	public void addNote(String reasonKey, String detail) {
		notes.add(ReportItem.of("", null, reasonKey, detail));
	}
}
