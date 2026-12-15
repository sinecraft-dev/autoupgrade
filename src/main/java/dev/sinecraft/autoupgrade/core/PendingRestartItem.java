package dev.sinecraft.autoupgrade.core;

public final class PendingRestartItem {
	public String name;
	public String path;
	public String version;
	public String kind;
	public String reasonKey;

	public PendingRestartItem() {
	}

	public PendingRestartItem(String name, String path, String version, String kind, String reasonKey) {
		this.name = name;
		this.path = path;
		this.version = version;
		this.kind = kind;
		this.reasonKey = reasonKey;
	}
}
