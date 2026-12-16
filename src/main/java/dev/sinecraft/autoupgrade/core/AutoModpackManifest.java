package dev.sinecraft.autoupgrade.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Clean-room model of the AutoModpack v5 HTTP sync documents (head, policy, journal).
 * Field names follow the documented wire format so exported packs stay readable by
 * AutoModpack-compatible tooling.
 */
public final class AutoModpackManifest {
	public static final String SCHEMA_VERSION = "1";
	public static final String AUTOMODPACK_VERSION = "5.0.0-rc.8";
	public static final String HEAD_ROUTE = "/head";
	public static final String JOURNAL_ROUTE = "/journal";
	public static final String OBJECTS_ROUTE = "/objects/";

	private AutoModpackManifest() {
	}

	public static final class Head {
		public String contentToken;
		public String policySha1;
		public String createdAt;
		public long journalHead;
		public String waitingMusicSha1 = "";
		public OwnershipLedger ownershipLedger;
		public Policy policy;
	}

	public static final class Policy {
		public String modpackId;
		public String modpackName = "";
		public String automodpackVersion = AUTOMODPACK_VERSION;
		public String loader;
		public String loaderVersion;
		public String mcVersion;
		public Map<String, Category> categories = new LinkedHashMap<>();
		public Map<String, Group> groups = new LinkedHashMap<>();
	}

	public static final class Category {
		public String name = "";
		public String description = "";
		public String selection = "";
		public List<String> groups = new ArrayList<>();
	}

	public static final class Group {
		public String name = "";
		public String description = "";
		public String category = "";
		public String selection = "REQUIRED";
		public List<String> requires = new ArrayList<>();
		public List<String> conflicts = new ArrayList<>();
		public List<Object> compatiblePlatforms = new ArrayList<>();
		public Map<String, PackFile> files = new LinkedHashMap<>();
	}

	public static final class PackFile {
		public String size;
		public boolean editable;
		public String sha1;
		public String murmur;
	}

	public static final class OwnershipLedger {
		public String modpackId;
		public List<LedgerEntry> entries = new ArrayList<>();
		public String digest;
	}

	public static final class LedgerEntry {
		public String logicalPath;
		public List<HashSize> historicalHashes = new ArrayList<>();
		public List<String> historicalGroupIds = new ArrayList<>();
		public String currentStatus = "PRESENT";
	}

	public static final class HashSize {
		public String sha1;
		public long size;
	}

	public static final class JournalEntry {
		public int schemaVersion = 1;
		public long seq;
		public String contentToken;
		public String policySha1;
		public String createdAt;
		public String notes = "";
		public List<Change> changes = new ArrayList<>();
	}

	public static final class Change {
		public String path;
		public long fromSize;
		public String toSha1;
		public long toSize;
	}
}
