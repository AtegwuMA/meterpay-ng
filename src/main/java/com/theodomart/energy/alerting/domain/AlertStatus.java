package com.theodomart.energy.alerting.domain;

/** OPEN, then optionally ACKNOWLEDGED (someone is on it), then RESOLVED. RESOLVED is final. */
public enum AlertStatus {

	OPEN, ACKNOWLEDGED, RESOLVED

}
