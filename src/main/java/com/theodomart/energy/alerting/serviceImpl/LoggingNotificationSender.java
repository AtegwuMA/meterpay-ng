package com.theodomart.energy.alerting.serviceImpl;

import com.theodomart.energy.alerting.service.Notification;
import com.theodomart.energy.alerting.service.NotificationSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The v1 sender: writes each notification to the log, which is where a demo or a developer sees them. Only ids and
 * the text go in the line; there are no contact details to leak.
 */
@Component
public class LoggingNotificationSender implements NotificationSender {

	private static final Logger log = LoggerFactory.getLogger(LoggingNotificationSender.class);

	@Override
	public void send(Notification notification) {
		log.info("Notification: recipientId={} audience={} topic={} alertId={} subject=\"{}\" message=\"{}\"",
				notification.recipientId(), notification.audience(), notification.topic(), notification.alertId(),
				notification.subject(), notification.message());
	}

}
