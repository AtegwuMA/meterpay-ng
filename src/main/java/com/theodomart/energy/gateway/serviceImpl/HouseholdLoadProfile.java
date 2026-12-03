package com.theodomart.energy.gateway.serviceImpl;

import java.time.LocalTime;

/**
 * A typical flat's demand through the day, for the reading simulator (M6-02): low overnight (fridge, a fan), a
 * morning peak as people get ready, a quieter day, and the evening peak when everyone is home with lights, TV, fans
 * and air conditioning. Whole watts, linear between the hours, so a reading never jumps on the hour.
 */
final class HouseholdLoadProfile {

	/** Watts at the start of each local hour, 00:00 to 23:00. */
	private static final int[] WATTS_AT_HOUR = { 180, 150, 140, 140, 150, 250, 600, 750, 500, 300, 280, 280, 320, 320,
			300, 300, 350, 500, 900, 1200, 1300, 1200, 800, 400 };

	private HouseholdLoadProfile() {
	}

	static int wattsAt(LocalTime time) {
		int hour = time.getHour();
		int from = WATTS_AT_HOUR[hour];
		int to = WATTS_AT_HOUR[(hour + 1) % 24];
		int secondOfHour = time.getMinute() * 60 + time.getSecond();
		return from + (to - from) * secondOfHour / 3600;
	}

}
