package com.theodomart.energy.gateway.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalTime;
import org.junit.jupiter.api.Test;

class HouseholdLoadProfileTest {

	@Test
	void theEveningPeakIsWellAboveTheNight() {
		assertThat(HouseholdLoadProfile.wattsAt(LocalTime.of(20, 0))).isEqualTo(1_300);
		assertThat(HouseholdLoadProfile.wattsAt(LocalTime.of(3, 0))).isEqualTo(140);
		assertThat(HouseholdLoadProfile.wattsAt(LocalTime.of(7, 0)))
			.isGreaterThan(HouseholdLoadProfile.wattsAt(LocalTime.of(11, 0)));
	}

	@Test
	void demandMovesSmoothlyBetweenHoursAndAcrossMidnight() {
		assertThat(HouseholdLoadProfile.wattsAt(LocalTime.of(18, 30))).isEqualTo(1_050);
		assertThat(HouseholdLoadProfile.wattsAt(LocalTime.of(23, 30))).isEqualTo(290);
	}

	@Test
	void everyMinuteOfTheDayDrawsSomething() {
		for (int minute = 0; minute < 24 * 60; minute++) {
			assertThat(HouseholdLoadProfile.wattsAt(LocalTime.of(minute / 60, minute % 60))).isPositive();
		}
	}

}
