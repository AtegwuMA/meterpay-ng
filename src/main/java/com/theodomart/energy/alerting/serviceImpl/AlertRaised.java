package com.theodomart.energy.alerting.serviceImpl;

import com.theodomart.energy.alerting.domain.AlertType;
import java.util.UUID;

/**
 * A Spring application event inside the alerting module, published when an alert is stored. Not a domain event: it
 * never leaves the module. {@link AlertNotifier} reads it once the alert's transaction has committed.
 *
 * @param details the alert's details, the payload of the event that raised it
 */
record AlertRaised(UUID alertId, UUID meterId, UUID landlordId, AlertType type, String details) {

}
