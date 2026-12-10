package com.theodomart.energy.telemetry.service;

import java.util.UUID;

public interface SupplyService {

	/**
	 * Opens the relay of a meter whose supply should be off: CUTOFF, or suspended with its credit run out (DESIGN 7.2,
	 * 17.9, M6-05). Safe to repeat, and safe against a purchase that restores the meter at the same moment: whatever
	 * the order, the relay ends open only if the supply should still be off. A meter with supply again, or
	 * decommissioned, is left alone.
	 *
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such meter
	 */
	void cutOff(UUID meterId);

	/**
	 * Loads the credit carried over from a replaced meter on the new device and closes its relay, which a refurbished
	 * device may have open (DESIGN 17.1, M7-07). Safe to repeat. With no credit carried it does nothing: the new
	 * meter's first reading puts it in service, and the zero-credit cutoff follows (7.2).
	 *
	 * @param replacedId the old meter, the push's reference
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such meter
	 */
	void startReplacement(UUID replacementId, UUID replacedId, long creditWh);

}
