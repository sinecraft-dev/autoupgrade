package dev.sinecraft.autoupgrade.core;

public final class ManifestEntry {
	public String kind;
	public String name;
	public String source;
	public String path;
	public String blob;
	public String sha1;
	public String sha512;
	public String sha256;
	public Long size;
	public BundleManifest.ModrinthRef modrinth;
	public BundleManifest.SourceRef sourceRef;
}
