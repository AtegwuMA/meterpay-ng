package com.theodomart.energy.telemetry.service;

import com.theodomart.energy.meter.service.RegisterMeterCommand;
import java.util.UUID;

/** Here and not in meter: it moves credit (vending) and checks settlements, and meter depends on neither. */
public interface MeterReplacementService {

	/**
	 * Replaces the landlord's meter with a new one on the same unit and moves its credit across, in one transaction
	 * (DESIGN 17.1, M7-07). The old meter's newest reading is its final one. Someone else's meter is a 404.
	 *
	 * @param command the new device. A null threshold keeps the old meter's
	 * @throws com.theodomart.energy.common.error.IllegalStateTransitionException if the meter is on no unit, suspended,
	 * already replaced, or waiting to be settled after a tenancy ended
	 * @throws com.theodomart.energy.common.error.DuplicateResourceException if a meter in use already has the new serial
	 * number or device
	 */
	MeterReplacementView replace(UUID landlordId, UUID meterId, RegisterMeterCommand command);

}
