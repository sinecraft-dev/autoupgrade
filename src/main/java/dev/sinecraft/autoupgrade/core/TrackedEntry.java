package dev.sinecraft.autoupgrade.core;

public final class TrackedEntry {
	public String projectId;
	public String versionId;
	public String versionNumber;
	public String modVersion;
	public String datePublished;
	public String kind;
	public String path;
	public String filename;
	public String name;
	public String versionType;
	public String sourceBundle;

	public TrackedEntry copy() {
		TrackedEntry copy = new TrackedEntry();
		copy.projectId = projectId;
		copy.versionId = versionId;
		copy.versionNumber = versionNumber;
		copy.modVersion = modVersion;
		copy.datePublished = datePublished;
		copy.kind = kind;
		copy.path = path;
		copy.filename = filename;
		copy.name = name;
		copy.versionType = versionType;
		copy.sourceBundle = sourceBundle;
		return copy;
	}

	public boolean isContentKind() {
		return BundleKind.fromManifestName(kind).map(BundleKind::isContent).orElse(false);
	}
}
