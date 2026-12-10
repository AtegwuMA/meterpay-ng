package com.theodomart.energy.alerting.serviceImpl;

import com.theodomart.energy.alerting.domain.AlertSeverity;
import com.theodomart.energy.alerting.domain.AlertType;
import com.theodomart.energy.alerting.service.Notification;
import com.theodomart.energy.alerting.service.NotificationSender;
import com.theodomart.energy.property.service.TenancyService;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Tells people about a new alert (M7-03). The landlord hears about every WARNING and CRITICAL alert on their meters;
 * an INFO alert (low credit) would only add noise for them. The unit's current tenant hears about LOW_CREDIT and
 * CUTOFF, the two they can act on by buying.
 * <p>
 * Runs after the alert commits, so nobody is told about an alert that rolled back. That makes it at most once: a
 * crash between the commit and the send loses the message, and a redelivered event finds its alert already raised and
 * sends nothing. For these messages a lost one is better than a repeated SMS, and the alert itself is never lost.
 */
@Component
public class AlertNotifier {

	static final String LANDLORD = "LANDLORD";

	static final String TENANT = "TENANT";

	private static final Logger log = LoggerFactory.getLogger(AlertNotifier.class);

	private final NotificationSender sender;

	private final TenancyService tenancies;

	private final ObjectMapper json;

	public AlertNotifier(NotificationSender sender, TenancyService tenancies, ObjectMapper json) {
		this.sender = sender;
		this.tenancies = tenancies;
		this.json = json;
	}

	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	void onAlertRaised(AlertRaised alert) {
		JsonNode details = json.readTree(alert.details());
		List<Notification> notifications = new ArrayList<>();
		if (alert.type().severity() != AlertSeverity.INFO) {
			notifications.add(new Notification(alert.landlordId(), LANDLORD, alert.type().name(),
					landlordSubject(alert.type()), landlordMessage(alert, details), alert.alertId()));
		}
		if (alert.type() == AlertType.LOW_CREDIT || alert.type() == AlertType.CUTOFF) {
			unitOf(details).flatMap(tenancies::activeTenantOf)
				.ifPresent(tenant -> notifications.add(new Notification(tenant, TENANT, alert.type().name(),
						tenantSubject(alert.type()), tenantMessage(alert.type(), details), alert.alertId())));
		}
		for (Notification notification : notifications) {
			try {
				sender.send(notification);
			}
			catch (RuntimeException ex) {
				// The alert is stored and listed either way; one failed message must not stop the next.
				log.error("Notification not sent: alertId={} recipientId={} audience={}", alert.alertId(),
						notification.recipientId(), notification.audience(), ex);
			}
		}
	}

	private static Optional<UUID> unitOf(JsonNode details) {
		String unit = details.path("unitId").asString("");
		return unit.isEmpty() ? Optional.empty() : Optional.of(UUID.fromString(unit));
	}

	static String landlordSubject(AlertType type) {
		return switch (type) {
			case LOW_CREDIT -> "A meter is low on credit";
			case CUTOFF -> "A meter has been cut off";
			case SETTLED_WITHOUT_FINAL_READING -> "A tenancy was settled without a final reading";
			case TAMPER_REGISTER_DECREASE, TAMPER_CONSUMPTION_WHILE_CUTOFF -> "Possible tampering on a meter";
			case READING_GAP -> "A meter has stopped reporting";
			case METER_REPLACED_UNBILLED_GAP -> "A replaced meter left some use unbilled";
		};
	}

	private static String landlordMessage(AlertRaised alert, JsonNode details) {
		String meter = "Meter " + alert.meterId();
		return switch (alert.type()) {
			case LOW_CREDIT -> meter + " has " + kwh(details.path("creditBalanceWh").asLong()) + " kWh of credit left.";
			case CUTOFF -> meter + " ran out of credit and its supply has been cut off.";
			case SETTLED_WITHOUT_FINAL_READING -> meter
					+ " sent no final reading, so the tenancy was settled on its last known reading. Please check it.";
			case TAMPER_REGISTER_DECREASE -> meter + "'s register went back from "
					+ kwh(details.path("previousRegisterWh").asLong()) + " to "
					+ kwh(details.path("registerWh").asLong())
					+ " kWh. It is held as suspected of tampering until you clear it.";
			case TAMPER_CONSUMPTION_WHILE_CUTOFF -> meter
					+ " recorded use while its supply was cut off. It is held as suspected of tampering until you clear it.";
			case READING_GAP -> meter + " has sent no reading since " + details.path("lastReadingAt").asString("")
					+ ". It may have lost power or its connection.";
			case METER_REPLACED_UNBILLED_GAP -> meter + " was replaced, but had sent no reading since "
					+ details.path("unbilledSince").asString("") + ". Any use after that was not billed.";
		};
	}

	static String tenantSubject(AlertType type) {
		return type == AlertType.CUTOFF ? "Your electricity is off" : "Your electricity credit is low";
	}

	private static String tenantMessage(AlertType type, JsonNode details) {
		if (type == AlertType.CUTOFF) {
			return "Your meter has run out of credit and its supply is off. Buy energy to turn it back on.";
		}
		return "Your meter has " + kwh(details.path("creditBalanceWh").asLong())
				+ " kWh of credit left. Buy more to keep your power on.";
	}

	/** Wh as kWh with one decimal, rounded down, in whole numbers only (no floating point for energy). */
	static String kwh(long wh) {
		String sign = wh < 0 ? "-" : "";
		long abs = Math.abs(wh);
		return sign + (abs / 1000) + "." + (abs % 1000 / 100);
	}

}
