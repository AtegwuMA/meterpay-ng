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
	SETTLED_WITHOUT_FINAL_READING(AlertSeverity.WARNING),

	/** The register went back ({@code MeterTamperDetected}, M7-02). */
	TAMPER_REGISTER_DECREASE(AlertSeverity.CRITICAL),

	/** The register rose on a cut off meter whose relay was reported open ({@code MeterTamperDetected}, M7-02). */
	TAMPER_CONSUMPTION_WHILE_CUTOFF(AlertSeverity.CRITICAL),

	/** No reading for 6 hours from a meter in service (M7-02). Often an outage, so only a warning. */
	READING_GAP(AlertSeverity.WARNING),

	/** A replaced meter had died, so use since its last reading was never billed ({@code MeterReplaced}, M7-07). */
	METER_REPLACED_UNBILLED_GAP(AlertSeverity.WARNING);

	private final AlertSeverity severity;

	AlertType(AlertSeverity severity) {
		this.severity = severity;
	}

	public AlertSeverity severity() {
		return severity;
	}

}
