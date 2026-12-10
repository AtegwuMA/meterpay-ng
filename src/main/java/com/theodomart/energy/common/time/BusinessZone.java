package com.theodomart.energy.common.time;

import java.time.ZoneId;

/** Days and months are the ones landlords and tenants see (DESIGN 6.1). At 23:30 UTC it is already tomorrow there. */
public final class BusinessZone {

	public static final ZoneId LAGOS = ZoneId.of("Africa/Lagos");

	private BusinessZone() {
	}

}
