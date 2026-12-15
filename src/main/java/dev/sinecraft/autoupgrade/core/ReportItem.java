package dev.sinecraft.autoupgrade.core;

public final class ReportItem {
	public String name;
	public String path;
	public String oldVersion;
	public String newVersion;
	public String version;
	public String oldModVersion;
	public String modVersion;
	public String reasonKey;
	public String detail;

	public ReportItem() {
	}

	public ReportItem(String name, String path, String oldVersion, String newVersion, String reasonKey, String detail) {
		this.name = name;
		this.path = path;
		this.oldVersion = oldVersion;
		this.newVersion = newVersion;
		this.reasonKey = reasonKey;
		this.detail = detail;
	}

	public static ReportItem of(String name, String path, String reasonKey, String detail) {
		return new ReportItem(name, path, null, null, reasonKey, detail);
	}

	public static ReportItem update(String name, String path, String oldVersion, String newVersion, String reasonKey, String detail) {
		return new ReportItem(name, path, oldVersion, newVersion, reasonKey, detail);
	}

	public ReportItem withVersion(String version) {
		this.version = version;
		if (this.newVersion == null) {
			this.newVersion = version;
		}
		return this;
	}
}
