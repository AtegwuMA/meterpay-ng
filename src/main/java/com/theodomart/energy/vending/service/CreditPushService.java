package com.theodomart.energy.vending.service;

import java.util.UUID;

public interface CreditPushService {

	/**
	 * Sends a purchase's energy to the meter's device, closes the relay if the purchase brought the meter back from
	 * CUTOFF, then marks the purchase CREDIT_PUSHED (DESIGN 8.2 step 5). Safe to repeat: an event delivered twice, or
	 * a retry after a failure, pushes the credit once, because the purchase id is the push's reference and a pushed
	 * purchase is skipped.
	 *
	 * <p>The gateway is called outside any transaction, so no database connection waits on a device.
	 *
	 * @param meterWasCutOff from {@code EnergyPurchased}: the purchase moved the meter out of CUTOFF
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such purchase or meter
	 */
	void push(UUID purchaseId, boolean meterWasCutOff);

}
