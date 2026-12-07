package com.theodomart.energy.alerting.domain;

/** How soon someone should look (DESIGN 6.2). */
public enum AlertSeverity {

	/** Worth knowing, nothing to do yet: a tenant is running low. */
	INFO,

	/** Needs attention: a unit has no power, or money was settled without the meter's final word. */
	WARNING,

	/** Something may be wrong with the meter or the money, such as tampering (M7-02). */
	CRITICAL

}
