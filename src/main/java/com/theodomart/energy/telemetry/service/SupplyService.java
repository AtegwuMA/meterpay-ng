package com.theodomart.energy.telemetry.service;

import java.util.UUID;

public interface SupplyService {

	/**
	 * Opens the relay of a meter that is CUTOFF (DESIGN 7.2, M6-05). Safe to repeat, and safe against a purchase that
	 * restores the meter at the same moment: whatever the order, the relay ends open only if the meter is still
	 * CUTOFF. A meter that is no longer CUTOFF, or is decommissioned, is left alone.
	 *
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such meter
	 */
	void cutOff(UUID meterId);

}
