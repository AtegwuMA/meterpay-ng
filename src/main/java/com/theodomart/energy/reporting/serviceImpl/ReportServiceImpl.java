package com.theodomart.energy.reporting.serviceImpl;

import com.theodomart.energy.common.error.InvalidRequestException;
import com.theodomart.energy.common.time.BusinessZone;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.property.service.PropertyService;
import com.theodomart.energy.property.service.UnitView;
import com.theodomart.energy.reporting.service.ConsumptionReportView;
import com.theodomart.energy.reporting.service.ConsumptionReportView.UnitConsumption;
import com.theodomart.energy.reporting.service.ReportService;
import com.theodomart.energy.reporting.service.RevenueReportView;
import com.theodomart.energy.reporting.service.RevenueReportView.Revenue;
import com.theodomart.energy.reporting.service.RevenueReportView.UnitRevenue;
import com.theodomart.energy.telemetry.service.SettledTenancy;
import com.theodomart.energy.telemetry.service.SettlementService;
import com.theodomart.energy.vending.service.EnergyReportService;
import com.theodomart.energy.vending.service.SalesTotals;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Puts together what each module adds up over its own tables (DESIGN 5.2 rule 2). A report takes the same few queries
 * however many units there are, all from one snapshot, so a purchase committing meanwhile is in all of it or none.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class ReportServiceImpl implements ReportService {

	/** Before there was anything to report. Also keeps absurd years away from the database. */
	static final YearMonth EARLIEST = YearMonth.of(2020, 1);

	private final PropertyService property;

	private final MeterService meters;

	private final EnergyReportService energy;

	private final SettlementService settlements;

	private final Clock clock;

	public ReportServiceImpl(PropertyService property, MeterService meters, EnergyReportService energy,
			SettlementService settlements, Clock clock) {
		this.property = property;
		this.meters = meters;
		this.energy = energy;
		this.settlements = settlements;
		this.clock = clock;
	}

	@Override
	public ConsumptionReportView consumption(UUID landlordId, UUID buildingId, YearMonth period) {
		// Access first, so a stranger gets the same 404 whatever period they ask for.
		List<UnitView> units = property.listAllUnits(landlordId, buildingId);
		Month month = monthOf(period);
		Map<UUID, UUID> unitOfMeter = unitOfMeter(units);

		Map<UUID, Long> byUnit = new HashMap<>();
		energy.consumedWh(unitOfMeter.keySet(), month.from(), month.to())
			.forEach((meter, wh) -> byUnit.merge(unitOfMeter.get(meter), wh, Math::addExact));

		List<UnitConsumption> lines = units.stream()
			.map(unit -> new UnitConsumption(unit.id(), unit.label(), byUnit.getOrDefault(unit.id(), 0L)))
			.toList();
		long total = lines.stream().mapToLong(UnitConsumption::consumedWh).reduce(0, Math::addExact);
		return new ConsumptionReportView(buildingId, month.period(), month.from(), month.to(), total, lines);
	}

	@Override
	public RevenueReportView revenue(UUID landlordId, UUID buildingId, YearMonth period) {
		List<UnitView> units = property.listAllUnits(landlordId, buildingId);
		Month month = monthOf(period);
		Map<UUID, UUID> unitOfMeter = unitOfMeter(units);

		Map<UUID, Revenue> byUnit = new HashMap<>();
		energy.sales(unitOfMeter.keySet(), month.from(), month.to())
			.forEach((meter, sales) -> byUnit.merge(unitOfMeter.get(meter), sold(sales), Revenue::plus));

		List<SettledTenancy> settled = settlements.settledBetween(unitOfMeter.keySet(), month.from(), month.to());
		Map<UUID, Long> refunds = energy.refundedByLandlordKobo(landlordId,
				settled.stream().map(SettledTenancy::tenancyId).toList());
		for (SettledTenancy tenancy : settled) {
			long kobo = refunds.getOrDefault(tenancy.tenancyId(), 0L);
			byUnit.merge(unitOfMeter.get(tenancy.meterId()), refunded(kobo), Revenue::plus);
		}

		List<UnitRevenue> lines = units.stream()
			.map(unit -> new UnitRevenue(unit.id(), unit.label(), byUnit.getOrDefault(unit.id(), Revenue.NONE)))
			.toList();
		Revenue total = lines.stream().map(UnitRevenue::revenue).reduce(Revenue.NONE, Revenue::plus);
		return new RevenueReportView(buildingId, month.period(), month.from(), month.to(), total, lines);
	}

	/** Replaced meters included: what was used and bought on them belongs to the unit all the same. */
	private Map<UUID, UUID> unitOfMeter(List<UnitView> units) {
		return meters.unitsByMeter(units.stream().map(UnitView::id).toList());
	}

	private static Revenue sold(SalesTotals sales) {
		return new Revenue(sales.purchases(), sales.energyWh(), sales.grossKobo(), sales.vatKobo(), sales.feeKobo(),
				sales.netKobo(), 0, sales.netKobo());
	}

	private static Revenue refunded(long kobo) {
		return new Revenue(0, 0, 0, 0, 0, 0, kobo, -kobo);
	}

	private Month monthOf(YearMonth requested) {
		YearMonth current = YearMonth.from(clock.instant().atZone(BusinessZone.LAGOS));
		YearMonth period = requested == null ? current : requested;
		if (period.isBefore(EARLIEST) || period.isAfter(current)) {
			throw new InvalidRequestException("period must be a month from " + EARLIEST + " to " + current + ".");
		}
		return new Month(period, startOf(period), startOf(period.plusMonths(1)));
	}

	private static Instant startOf(YearMonth month) {
		return month.atDay(1).atStartOfDay(BusinessZone.LAGOS).toInstant();
	}

	private record Month(YearMonth period, Instant from, Instant to) {
	}

}
