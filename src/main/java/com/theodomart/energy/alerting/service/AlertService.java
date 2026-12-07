package com.theodomart.energy.alerting.service;

import java.util.UUID;
import org.springframework.data.domain.Page;

public interface AlertService {

	/**
	 * Raises an alert for the meter's landlord, once per event: a redelivered event changes nothing.
	 *
	 * @return true if this call raised it
	 * @throws IllegalArgumentException if there is no such alert type
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such meter
	 */
	boolean raise(RaiseAlertCommand command);

	/**
	 * The landlord's alerts, newest first.
	 *
	 * @param status OPEN, ACKNOWLEDGED or RESOLVED, or null for all of them
	 * @throws com.theodomart.energy.common.error.InvalidRequestException if the status is not one of those
	 */
	Page<AlertView> list(UUID landlordId, String status, int page, int size);

	/**
	 * OPEN to ACKNOWLEDGED. An acknowledged alert is returned as it is. Someone else's alert is a 404.
	 *
	 * @throws com.theodomart.energy.common.error.IllegalStateTransitionException if it is resolved
	 */
	AlertView acknowledge(UUID landlordId, UUID alertId);

	/** OPEN or ACKNOWLEDGED to RESOLVED. A resolved alert is returned as it is. Someone else's alert is a 404. */
	AlertView resolve(UUID landlordId, UUID alertId);

}
