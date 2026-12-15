package dev.sinecraft.autoupgrade.core;

import java.util.ArrayList;
import java.util.List;

public final class StateData {
	public int schema = 1;
	public List<TrackedEntry> tracked = new ArrayList<>();
	public List<PendingRestartItem> pendingRestart = new ArrayList<>();
	public String lastCheckAt;
	public OperationReport lastReport;

	public void normalize() {
		if (tracked == null) {
			tracked = new ArrayList<>();
		}
		if (pendingRestart == null) {
			pendingRestart = new ArrayList<>();
		}
	}
}
