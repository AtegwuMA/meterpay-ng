package com.theodomart.energy.alerting.service;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * @param sourceEventId the event that raised it: one alert per event
 * @param type an alert type name, such as {@code CUTOFF}
 * @param details JSON kept with the alert, the event's payload
 * @param raisedAt when the event happened
 */
public record RaiseAlertCommand(UUID sourceEventId, UUID meterId, String type, String details, Instant raisedAt) {

	public RaiseAlertCommand {
		Objects.requireNonNull(sourceEventId, "sourceEventId");
		Objects.requireNonNull(meterId, "meterId");
		Objects.requireNonNull(type, "type");
		Objects.requireNonNull(details, "details");
		Objects.requireNonNull(raisedAt, "raisedAt");
	}

}
