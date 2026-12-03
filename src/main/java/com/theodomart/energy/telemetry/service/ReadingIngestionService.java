package com.theodomart.energy.telemetry.service;

import com.theodomart.energy.gateway.service.MeterReading;

public interface ReadingIngestionService {

	/**
	 * Stores the reading unless the meter already has one at the same instant. Safe to repeat.
	 *
	 * @throws IllegalArgumentException if the reading is incomplete, has a negative register, or is dated further in
	 * the future than a meter's clock may drift
	 * @throws org.springframework.dao.DataIntegrityViolationException if there is no such meter or no partition for
	 * its month
	 */
	IngestOutcome ingest(MeterReading reading);

}
