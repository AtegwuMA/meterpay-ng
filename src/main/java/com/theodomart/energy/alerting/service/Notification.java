package com.theodomart.energy.alerting.service;

import java.util.Objects;
import java.util.UUID;

/**
 * One message to one user about an alert (M7-03). It names the user, not an address: an email or SMS adapter looks up
 * where to send it, so contact details never travel with the message or reach a log.
 *
 * @param audience LANDLORD or TENANT, which decided the wording
 * @param topic the alert type it is about, such as {@code CUTOFF}
 */
public record Notification(UUID recipientId, String audience, String topic, String subject, String message,
		UUID alertId) {

	public Notification {
		Objects.requireNonNull(recipientId, "recipientId");
		Objects.requireNonNull(audience, "audience");
		Objects.requireNonNull(topic, "topic");
		Objects.requireNonNull(subject, "subject");
		Objects.requireNonNull(message, "message");
		Objects.requireNonNull(alertId, "alertId");
	}

}
