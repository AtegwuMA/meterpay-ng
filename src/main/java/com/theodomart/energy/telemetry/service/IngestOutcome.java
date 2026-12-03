package com.theodomart.energy.telemetry.service;

/** What happened to one reading (DESIGN 8.3). */
public enum IngestOutcome {

	/** Stored, and the newest reading of its meter: the one consumption is measured from (M6-04). */
	STORED,

	/** Stored, but the meter already has a newer reading: kept as history, never deducted from. */
	LATE,

	/** The meter already has a reading at that instant: nothing stored. */
	DUPLICATE

}
