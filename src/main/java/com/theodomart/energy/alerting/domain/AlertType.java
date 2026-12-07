package com.theodomart.energy.alerting.domain;

/** What an alert is about, each with its severity (DESIGN 6.2). */
public enum AlertType {

	/** A meter moved to LOW_CREDIT ({@code LowCredit}). */
	LOW_CREDIT(AlertSeverity.INFO),

	/** A meter's credit ran out and its supply is cut ({@code MeterCutoff}). */
	CUTOFF(AlertSeverity.WARNING),

	/**
	 * A tenancy's meter was settled from its last known reading because no final reading came within the timeout
	 * (DESIGN 17.10): the refund may not match what was used, so someone should check the meter.
	 */
	SETTLED_WITHOUT_FINAL_READING(AlertSeverity.WARNING);

	private final AlertSeverity severity;

	AlertType(AlertSeverity severity) {
		this.severity = severity;
	}

	public AlertSeverity severity() {
		return severity;
	}

}
