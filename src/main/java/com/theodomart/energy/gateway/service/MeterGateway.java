package com.theodomart.energy.gateway.service;

import com.theodomart.energy.common.domain.Energy;
import java.util.UUID;

/**
 * The only way the platform talks to a physical meter (DESIGN 4, 7.2 and ADR-0009): the simulator now, a Tuya adapter
 * later. Commands only. Readings come the other way, through Kafka (DESIGN 8.3).
 *
 * <p>Callers retry a command that fails (M5-05), so every implementation must make a repeat harmless: a credit push
 * is identified by its reference and applied once, and setting the relay to the state it is in changes nothing.
 */
public interface MeterGateway {

	/**
	 * Adds purchased energy to the device's own credit register, so the meter enforces it even when it cannot reach
	 * the cloud (edge enforcement, DESIGN 7.2).
	 *
	 * @param referenceId the purchase the energy came from; a push with a reference already applied changes nothing
	 * @throws IllegalArgumentException if the energy is not positive or the device is not one this gateway drives
	 */
	void pushCredit(MeterDevice device, Energy energy, UUID referenceId);

	/**
	 * Opens the relay (supply off) or closes it (supply on).
	 *
	 * @throws IllegalArgumentException if the device is not one this gateway drives
	 */
	void setRelay(MeterDevice device, RelayState state);

}
