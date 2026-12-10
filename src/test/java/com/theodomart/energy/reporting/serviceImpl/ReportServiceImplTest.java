package com.theodomart.energy.reporting.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.theodomart.energy.common.error.InvalidRequestException;
import com.theodomart.energy.common.error.ResourceNotFoundException;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.property.service.PropertyService;
import com.theodomart.energy.property.service.UnitView;
import com.theodomart.energy.reporting.service.ConsumptionReportView.UnitConsumption;
import com.theodomart.energy.reporting.service.RevenueReportView;
import com.theodomart.energy.reporting.service.RevenueReportView.Revenue;
import com.theodomart.energy.telemetry.service.SettledTenancy;
import com.theodomart.energy.telemetry.service.SettlementService;
import com.theodomart.energy.vending.service.EnergyReportService;
import com.theodomart.energy.vending.service.SalesTotals;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ReportServiceImplTest {

	/** Still November in UTC, already 1 December in Lagos. */
	private static final Instant NOW = Instant.parse("2026-11-30T23:30:00Z");

	private static final YearMonth NOVEMBER = YearMonth.of(2026, 11);

	private static final Instant FROM = Instant.parse("2026-10-31T23:00:00Z");

	private static final Instant TO = Instant.parse("2026-11-30T23:00:00Z");

	private final PropertyService property = mock();

	private final MeterService meters = mock();

	private final EnergyReportService energy = mock();

	private final SettlementService settlements = mock();

	private final ReportServiceImpl service = new ReportServiceImpl(property, meters, energy, settlements,
			Clock.fixed(NOW, ZoneOffset.UTC));

	private final UUID landlord = UUID.randomUUID();

	private final UUID building = UUID.randomUUID();

	private final UnitView flat1 = new UnitView(UUID.randomUUID(), building, "Flat 1", NOW);

	private final UnitView flat2 = new UnitView(UUID.randomUUID(), building, "Flat 2", NOW);

	private final UnitView empty = new UnitView(UUID.randomUUID(), building, "Flat 3", NOW);

	private final UUID replaced = UUID.randomUUID();

	private final UUID inUse = UUID.randomUUID();

	private final UUID other = UUID.randomUUID();

	private final Map<UUID, UUID> unitOfMeter = Map.of(replaced, flat1.id(), inUse, flat1.id(), other, flat2.id());

	@BeforeEach
	void threeUnitsOneWithAReplacedMeterAndOneWithNone() {
		when(property.listAllUnits(landlord, building)).thenReturn(List.of(flat1, flat2, empty));
		when(meters.unitsByMeter(List.of(flat1.id(), flat2.id(), empty.id()))).thenReturn(unitOfMeter);
	}

	@Test
	void consumptionIsAddedUpPerUnitAcrossItsMeters() {
		when(energy.consumedWh(unitOfMeter.keySet(), FROM, TO)).thenReturn(Map.of(replaced, 700L, inUse, 300L));

		var report = service.consumption(landlord, building, NOVEMBER);

		assertThat(report.consumedWh()).isEqualTo(1_000);
		assertThat(report.units()).containsExactly(new UnitConsumption(flat1.id(), "Flat 1", 1_000),
				new UnitConsumption(flat2.id(), "Flat 2", 0), new UnitConsumption(empty.id(), "Flat 3", 0));
		assertThat(report.from()).isEqualTo(FROM);
		assertThat(report.to()).isEqualTo(TO);
	}

	@Test
	void revenueIsSalesLessTheLandlordsShareOfRefunds() {
		UUID ended = UUID.randomUUID();
		UUID endedWithNothingLeft = UUID.randomUUID();
		when(energy.sales(unitOfMeter.keySet(), FROM, TO)).thenReturn(Map.of(replaced,
				new SalesTotals(2, 1_000, 70, 20, 910, 4_000), inUse, new SalesTotals(1, 500, 35, 10, 455, 2_000)));
		when(settlements.settledBetween(unitOfMeter.keySet(), FROM, TO))
			.thenReturn(List.of(new SettledTenancy(ended, other), new SettledTenancy(endedWithNothingLeft, inUse)));
		when(energy.refundedByLandlordKobo(landlord, List.of(ended, endedWithNothingLeft)))
			.thenReturn(Map.of(ended, 400L));

		RevenueReportView report = service.revenue(landlord, building, NOVEMBER);

		assertThat(report.units()).extracting(RevenueReportView.UnitRevenue::revenue)
			.containsExactly(new Revenue(3, 6_000, 1_500, 105, 30, 1_365, 0, 1_365),
					new Revenue(0, 0, 0, 0, 0, 0, 400, -400), Revenue.NONE);
		assertThat(report.total()).isEqualTo(new Revenue(3, 6_000, 1_500, 105, 30, 1_365, 400, 965));
	}

	@Test
	void aReportAsksEachModuleOnceHoweverManyUnitsThereAre() {
		service.revenue(landlord, building, NOVEMBER);

		verify(property).listAllUnits(landlord, building);
		verify(meters).unitsByMeter(any());
		verify(energy).sales(any(), any(), any());
		verify(settlements).settledBetween(any(), any(), any());
		verify(energy).refundedByLandlordKobo(any(), any());
		verifyNoMoreInteractions(property, meters, energy, settlements);
	}

	@Test
	void thePeriodDefaultsToTheCurrentMonthInLagos() {
		var report = service.consumption(landlord, building, null);

		assertThat(report.period()).isEqualTo(YearMonth.of(2026, 12));
		assertThat(report.from()).isEqualTo(TO);
	}

	@Test
	void aMonthNotBegunOrBeforeThereWasAnythingIsRefused() {
		for (YearMonth bad : List.of(YearMonth.of(2027, 1), YearMonth.of(2019, 12), YearMonth.of(-999_999_999, 1))) {
			assertThatThrownBy(() -> service.revenue(landlord, building, bad))
				.isInstanceOf(InvalidRequestException.class)
				.hasMessage("period must be a month from 2020-01 to 2026-12.");
		}
		verifyNoInteractions(energy);
	}

	@Test
	void aStrangerGetsTheSame404WhateverThePeriod() {
		when(property.listAllUnits(landlord, building)).thenThrow(new ResourceNotFoundException("Not found."));

		assertThatThrownBy(() -> service.consumption(landlord, building, YearMonth.of(2027, 1)))
			.isInstanceOf(ResourceNotFoundException.class);
	}

}
