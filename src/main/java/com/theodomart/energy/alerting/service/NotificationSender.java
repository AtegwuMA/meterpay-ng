package com.theodomart.energy.alerting.service;

/**
 * How alerts reach people (M7-03). v1 has one implementation, which logs. An email or SMS adapter implements this
 * interface and replaces the logging bean: it resolves the recipient's contact details itself, and must not throw for
 * a delivery failure the user can do nothing about, so one failed message never stops the others.
 */
public interface NotificationSender {

	void send(Notification notification);

}
