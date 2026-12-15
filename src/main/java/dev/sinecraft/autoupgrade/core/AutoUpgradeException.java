package dev.sinecraft.autoupgrade.core;

public final class AutoUpgradeException extends Exception {
	private final String reasonKey;
	private final String detail;
	private final boolean network;

	public AutoUpgradeException(String reasonKey) {
		this(reasonKey, null, false, null);
	}

	public AutoUpgradeException(String reasonKey, String detail) {
		this(reasonKey, detail, false, null);
	}

	public AutoUpgradeException(String reasonKey, String detail, boolean network) {
		this(reasonKey, detail, network, null);
	}

	public AutoUpgradeException(String reasonKey, String detail, Throwable cause) {
		this(reasonKey, detail, false, cause);
	}

	private AutoUpgradeException(String reasonKey, String detail, boolean network, Throwable cause) {
		super(reasonKey + (detail == null || detail.isBlank() ? "" : ": " + detail), cause);
		this.reasonKey = reasonKey;
		this.detail = detail;
		this.network = network;
	}

	public String reasonKey() {
		return reasonKey;
	}

	public String detail() {
		return detail;
	}

	public boolean isNetwork() {
		return network;
	}
}
