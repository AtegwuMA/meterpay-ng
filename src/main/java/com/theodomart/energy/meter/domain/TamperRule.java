package com.theodomart.energy.meter.domain;

/** The reading patterns that suggest someone has interfered with a meter (DESIGN 8.3, M7-02). */
public enum TamperRule {

	/** The register went back. A counter only counts up, so it was reset, replaced or rewound. */
	REGISTER_DECREASE,

	/** The register rose on a CUTOFF meter that had already reported its relay open: power is going round it. */
	CONSUMPTION_WHILE_CUTOFF

}
