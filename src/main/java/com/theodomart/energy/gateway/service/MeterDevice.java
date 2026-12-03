package com.theodomart.energy.gateway.service;

import java.util.Objects;
import java.util.UUID;

/**
 * Which physical device a command is for, in the terms each gateway needs: the simulator knows meters by id, a Tuya
 * device by its own id. Strings, not the meter module's enum, because this module may not depend on meter.domain.
 *
 * @param gatewayType {@code SIMULATED} or {@code TUYA}, as on the meter
 * @param externalDeviceId the vendor's device id; null for a simulated meter
 */
public record MeterDevice(UUID meterId, String gatewayType, String externalDeviceId) {

	public MeterDevice {
		Objects.requireNonNull(meterId, "meterId");
		Objects.requireNonNull(gatewayType, "gatewayType");
	}

}
