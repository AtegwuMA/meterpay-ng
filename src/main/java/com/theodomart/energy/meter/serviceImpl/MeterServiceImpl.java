package com.theodomart.energy.meter.serviceImpl;

import com.theodomart.energy.audit.service.AuditRecord;
import com.theodomart.energy.audit.service.AuditService;
import com.theodomart.energy.common.domain.Energy;
import com.theodomart.energy.common.domain.Role;
import com.theodomart.energy.common.error.DuplicateResourceException;
import com.theodomart.energy.common.error.InvalidRequestException;
import com.theodomart.energy.common.error.ResourceNotFoundException;
import com.theodomart.energy.common.persistence.ConstraintViolations;
import com.theodomart.energy.meter.domain.GatewayType;
import com.theodomart.energy.meter.domain.Meter;
import com.theodomart.energy.meter.domain.MeterStatus;
import com.theodomart.energy.meter.domain.RecordedReading;
import com.theodomart.energy.meter.event.LowCredit;
import com.theodomart.energy.meter.event.MeterCutoff;
import com.theodomart.energy.meter.event.MeterTamperDetected;
import com.theodomart.energy.meter.repository.MeterRepository;
import com.theodomart.energy.meter.service.InstalledMeterView;
import com.theodomart.energy.meter.service.MeterDeviceView;
import com.theodomart.energy.meter.service.MeterReplacement;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.meter.service.MeterView;
import com.theodomart.energy.meter.service.RegisterMeterCommand;
import com.theodomart.energy.meter.service.SilentMeterView;
import com.theodomart.energy.meter.service.TenantTenancyView;
import com.theodomart.energy.meter.service.TenantTenancyView.TenantMeterView;
import com.theodomart.energy.outbox.service.OutboxWriter;
import com.theodomart.energy.property.service.ActiveTenancy;
import com.theodomart.energy.property.service.TenancyService;
import com.theodomart.energy.security.service.CurrentUser;
import com.theodomart.energy.security.service.OwnershipService;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MeterServiceImpl implements MeterService {

	/** 5 kWh, a few days of use for a typical flat. Landlords can set their own when registering. */
	static final long DEFAULT_LOW_CREDIT_THRESHOLD_WH = 5_000;

	private static final Logger log = LoggerFactory.getLogger(MeterServiceImpl.class);

	private final MeterRepository meters;

	private final OwnershipService ownership;

	private final TenancyService tenancies;

	private final OutboxWriter outbox;

	private final AuditService audit;

	private final Clock clock;

	public MeterServiceImpl(MeterRepository meters, OwnershipService ownership, TenancyService tenancies,
			OutboxWriter outbox, AuditService audit, Clock clock) {
		this.meters = meters;
		this.ownership = ownership;
		this.tenancies = tenancies;
		this.outbox = outbox;
		this.audit = audit;
		this.clock = clock;
	}

	@Override
	@Transactional
	public MeterView register(UUID landlordId, RegisterMeterCommand command) {
		Meter meter = newMeter(landlordId, command, DEFAULT_LOW_CREDIT_THRESHOLD_WH, clock.instant());
		save(meter);
		audit.record(new AuditRecord(landlordId, "METER_REGISTERED", "METER", meter.getId(),
				Map.of("serialNumber", meter.getSerialNumber(), "gatewayType", meter.getGatewayType().name(),
						"lowCreditThresholdWh", meter.getLowCreditThresholdWh())));
		log.info("Meter registered: meterId={} landlordId={}", meter.getId(), landlordId);
		return toView(meter);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public MeterReplacement replace(UUID landlordId, UUID meterId, RegisterMeterCommand command) {
		// Locked, so a purchase or reading of the old meter either commits first and is carried over, or sees it gone.
		Meter old = meters.findByIdForUpdate(meterId)
			.filter(found -> found.getLandlordId().equals(landlordId))
			.orElseThrow(() -> notFound(meterId));
		Instant now = clock.instant();
		Instant unbilledSince = old.getLastReadingAt() != null ? old.getLastReadingAt() : old.getAssignedAt();
		old.decommissionForReplacement(now);
		// Flushed before the insert: the unit and the serial are unique among meters in use.
		meters.saveAndFlush(old);
		Meter replacement = newMeter(landlordId, command, old.getLowCreditThresholdWh(), now);
		replacement.assignToUnit(old.getUnitId(), now);
		save(replacement);
		return new MeterReplacement(toView(old), unbilledSince, toView(replacement));
	}

	private static Meter newMeter(UUID landlordId, RegisterMeterCommand command, long defaultThresholdWh, Instant now) {
		long threshold = command.lowCreditThresholdWh() == null ? defaultThresholdWh : command.lowCreditThresholdWh();
		try {
			return Meter.register(landlordId, command.serialNumber(), GatewayType.valueOf(command.gatewayType()),
					command.externalDeviceId(), threshold, now);
		}
		catch (IllegalArgumentException ex) {
			throw new InvalidRequestException(ex.getMessage() + ".");
		}
	}

	private void save(Meter meter) {
		try {
			meters.saveAndFlush(meter);
		}
		catch (DataIntegrityViolationException ex) {
			String constraint = ConstraintViolations.constraintName(ex);
			if ("uk_meters_serial_number".equals(constraint)) {
				throw new DuplicateResourceException("A meter with this serial number is already registered.");
			}
			if ("uk_meters_device".equals(constraint)) {
				throw new DuplicateResourceException("A meter with this device id is already registered.");
			}
			throw ex;
		}
	}

	@Override
	@Transactional
	public MeterView assignToUnit(UUID landlordId, UUID meterId, UUID unitId) {
		Meter meter = ownedMeter(landlordId, meterId);
		ownership.requireUnitOwner(landlordId, unitId);
		try {
			meter.assignToUnit(unitId, clock.instant());
			// The UNIQUE constraint decides who gets the unit: a lookup first would race with a concurrent assign.
			meters.flush();
		}
		catch (IllegalStateException ex) {
			throw new DuplicateResourceException("This meter is already assigned to another unit.");
		}
		catch (DataIntegrityViolationException ex) {
			if ("uk_meters_unit_id".equals(ConstraintViolations.constraintName(ex))) {
				throw new DuplicateResourceException("This unit already has a meter.");
			}
			throw ex;
		}
		audit.record(new AuditRecord(landlordId, "METER_ASSIGNED", "METER", meterId, Map.of("unitId", unitId)));
		log.info("Meter assigned: meterId={} unitId={}", meterId, unitId);
		return toView(meter);
	}

	@Override
	@Transactional(readOnly = true)
	public MeterView get(CurrentUser user, UUID meterId) {
		return meters.findById(meterId)
			.filter(meter -> canRead(user, meter))
			.map(MeterServiceImpl::toView)
			.orElseThrow(() -> notFound(meterId));
	}

	@Override
	@Transactional
	public MeterView suspend(UUID landlordId, UUID meterId) {
		Meter meter = ownedMeter(landlordId, meterId);
		meter.suspend(clock.instant());
		// Flushed so a request that loses the version check fails here, before logging a change that rolled back.
		meters.flush();
		auditStatusChange(landlordId, "METER_SUSPENDED", meter, meter.getStatusBeforeSuspension());
		log.info("Meter suspended: meterId={} landlordId={} from={}", meterId, landlordId,
				meter.getStatusBeforeSuspension());
		return toView(meter);
	}

	@Override
	@Transactional
	public MeterView resume(UUID landlordId, UUID meterId) {
		Meter meter = ownedMeter(landlordId, meterId);
		// No relay command (DESIGN 17.9): a meter resuming into CUTOFF had its relay opened when its credit ran out.
		meter.resume(clock.instant());
		meters.flush();
		auditStatusChange(landlordId, "METER_RESUMED", meter, MeterStatus.SUSPENDED);
		log.info("Meter resumed: meterId={} landlordId={} to={}", meterId, landlordId, meter.getStatus());
		return toView(meter);
	}

	@Override
	@Transactional(readOnly = true)
	public List<TenantTenancyView> listTenancies(UUID tenantId) {
		List<ActiveTenancy> active = tenancies.findActiveTenancies(tenantId);
		if (active.isEmpty()) {
			return List.of();
		}
		// One query for all the units, not one per tenancy. toMap cannot collide: a unit has one meter in use.
		Map<UUID, Meter> meterByUnit = meters
			.findByUnitIdInAndStatusNot(active.stream().map(ActiveTenancy::unitId).toList(), MeterStatus.DECOMMISSIONED)
			.stream()
			.collect(Collectors.toMap(Meter::getUnitId, Function.identity()));
		return active.stream().map(tenancy -> toTenantView(tenancy, meterByUnit.get(tenancy.unitId()))).toList();
	}

	// Last in each transaction: the audit lock is held until commit, so nothing should queue behind it.
	private void auditStatusChange(UUID landlordId, String action, Meter meter, MeterStatus from) {
		audit.record(new AuditRecord(landlordId, action, "METER", meter.getId(),
				Map.of("from", from.name(), "to", meter.getStatus().name())));
	}

	private Meter ownedMeter(UUID landlordId, UUID meterId) {
		return meters.findById(meterId)
			.filter(found -> found.getLandlordId().equals(landlordId))
			.orElseThrow(() -> notFound(meterId));
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Energy creditBalance(UUID meterId) {
		return Energy.ofWh(meters.findById(meterId).orElseThrow(() -> notFound(meterId)).getCreditBalanceWh());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Energy changeCredit(UUID meterId, Energy delta) {
		Meter meter = meters.findById(meterId).orElseThrow(() -> notFound(meterId));
		meter.changeCredit(delta, clock.instant());
		meters.saveAndFlush(meter);
		return Energy.ofWh(meter.getCreditBalanceWh());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public MeterView lockForPurchase(UUID meterId) {
		return toView(meters.findByIdForUpdate(meterId).orElseThrow(() -> notFound(meterId)));
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<MeterView> findOnUnit(UUID unitId) {
		return meters.findByUnitIdAndStatusNot(unitId, MeterStatus.DECOMMISSIONED).map(MeterServiceImpl::toView);
	}

	@Override
	@Transactional(readOnly = true)
	public List<UUID> meterHistory(UUID meterId) {
		Meter meter = meters.findById(meterId).orElseThrow(() -> notFound(meterId));
		return meter.getUnitId() == null ? List.of(meterId)
				: meters.findByUnitId(meter.getUnitId()).stream().map(Meter::getId).toList();
	}

	@Override
	@Transactional(readOnly = true)
	public Map<UUID, UUID> unitsByMeter(Collection<UUID> unitIds) {
		return meters.findByUnitIdIn(unitIds).stream().collect(Collectors.toMap(Meter::getId, Meter::getUnitId));
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public MeterView lockForSettlement(UUID meterId) {
		return lockForPurchase(meterId);
	}

	@Override
	@Transactional
	public MeterView clearTamper(UUID landlordId, UUID meterId) {
		Meter meter = ownedMeter(landlordId, meterId);
		meter.clearTamper(clock.instant());
		meters.flush();
		auditStatusChange(landlordId, "METER_TAMPER_CLEARED", meter, MeterStatus.TAMPER_SUSPECTED);
		log.info("Meter tamper suspicion cleared: meterId={} landlordId={} to={}", meterId, landlordId,
				meter.getStatus());
		return toView(meter);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean restoreAfterPurchase(UUID meterId, Energy credited) {
		Meter meter = meters.findById(meterId).orElseThrow(() -> notFound(meterId));
		MeterStatus before = meter.getStatus();
		boolean reconnected = meter.restoreAfterPurchase(credited, clock.instant());
		if (meter.getStatus() != before) {
			meters.saveAndFlush(meter);
			log.info("Meter restored by a purchase: meterId={} from={} to={}", meterId, before, meter.getStatus());
		}
		return reconnected;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Energy recordReading(UUID meterId, long registerWh, boolean relayClosed, Instant readAt) {
		Meter meter = meters.findById(meterId).orElseThrow(() -> notFound(meterId));
		if (meter.getStatus() == MeterStatus.DECOMMISSIONED) {
			// Stored as history, but the row is closed: no baseline, no bill (DESIGN 17.1).
			log.warn("Reading for a decommissioned meter not applied: meterId={} readAt={}", meterId, readAt);
			return Energy.ZERO;
		}
		MeterStatus before = meter.getStatus();
		long previousRegisterWh = meter.getLastRegisterWh();
		Instant now = clock.instant();
		RecordedReading recorded = meter.recordReading(registerWh, relayClosed, readAt, now);
		meters.saveAndFlush(meter);
		if (recorded.tamper() != null) {
			// DESIGN 8.3 step 5: a register that went back is not billed, and the baseline moves to it, so use after
			// a reset or a replaced counter is billed from here on. Either rule raises its alert (M7-02).
			outbox.write(new MeterTamperDetected(meterId, meter.getUnitId(), recorded.tamper().name(),
					previousRegisterWh, registerWh, readAt, meter.getStatus().name(), now));
			log.warn("Tamper rule broken: meterId={} rule={} previousWh={} registerWh={} readAt={} from={} to={}",
					meterId, recorded.tamper(), previousRegisterWh, registerWh, readAt, before, meter.getStatus());
		}
		else if (meter.getStatus() != before) {
			log.info("Meter in service with its first reading: meterId={} from={} to={}", meterId, before,
					meter.getStatus());
		}
		return Energy.ofWh(recorded.billableWh());
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void checkCreditThresholds(UUID meterId, Energy deducted) {
		Meter meter = meters.findById(meterId).orElseThrow(() -> notFound(meterId));
		Instant now = clock.instant();
		if (meter.cutOffIfDue(now)) {
			meters.saveAndFlush(meter);
			outbox.write(new MeterCutoff(meterId, meter.getUnitId(), meter.getCreditBalanceWh(), now));
			log.info("Meter cut off, no credit left: meterId={} creditWh={}", meterId, meter.getCreditBalanceWh());
			return;
		}
		boolean creditJustRanOut = meter.getCreditBalanceWh() <= 0 && meter.getCreditBalanceWh() + deducted.wh() > 0;
		boolean keepsItsState = meter.getStatus() == MeterStatus.SUSPENDED
				|| meter.getStatus() == MeterStatus.TAMPER_SUSPECTED;
		if (keepsItsState && creditJustRanOut && !meter.supplyAllowed()) {
			// DESIGN 17.9, M7-02: the state stays, but the zero-credit cutoff still applies to the supply. Written
			// once, as the credit runs out, not on every reading after.
			outbox.write(new MeterCutoff(meterId, meter.getUnitId(), meter.getCreditBalanceWh(), now));
			log.info("Meter out of credit, supply to be cut: meterId={} status={} creditWh={}", meterId,
					meter.getStatus(), meter.getCreditBalanceWh());
			return;
		}
		if (meter.enterLowCreditIfDue(now)) {
			meters.saveAndFlush(meter);
			outbox.write(new LowCredit(meterId, meter.getUnitId(), meter.getCreditBalanceWh(),
					meter.getLowCreditThresholdWh(), now));
			log.info("Meter low on credit: meterId={} creditWh={} thresholdWh={}", meterId,
					meter.getCreditBalanceWh(), meter.getLowCreditThresholdWh());
		}
	}

	@Override
	@Transactional(readOnly = true)
	public MeterDeviceView device(UUID meterId) {
		Meter m = meters.findById(meterId).orElseThrow(() -> notFound(meterId));
		return new MeterDeviceView(m.getId(), m.getGatewayType().name(), m.getExternalDeviceId(), m.getStatus().name(),
				m.supplyAllowed());
	}

	@Override
	@Transactional(readOnly = true)
	public List<SilentMeterView> silentSince(Instant before) {
		return meters.findInServiceSilentSince(before)
			.stream()
			.map(m -> new SilentMeterView(m.getId(), m.getUnitId(), m.getLastReadingAt()))
			.toList();
	}

	@Override
	@Transactional(readOnly = true)
	public UUID landlordOf(UUID meterId) {
		return meters.findById(meterId).orElseThrow(() -> notFound(meterId)).getLandlordId();
	}

	@Override
	@Transactional(readOnly = true)
	public List<InstalledMeterView> installedMeters(String gatewayType) {
		return meters
			.findByGatewayTypeAndUnitIdIsNotNullAndStatusNot(GatewayType.valueOf(gatewayType),
					MeterStatus.DECOMMISSIONED)
			.stream()
			.map(m -> new InstalledMeterView(m.getId(), m.getStatus().name(),
					m.getLastReadingAt() == null ? null : m.getLastRegisterWh()))
			.toList();
	}

	private boolean canRead(CurrentUser user, Meter meter) {
		if (user.role() == Role.LANDLORD) {
			return meter.getLandlordId().equals(user.id());
		}
		return user.role() == Role.TENANT && meter.getUnitId() != null
				&& tenancies.isActiveTenant(user.id(), meter.getUnitId());
	}

	private static ResourceNotFoundException notFound(UUID meterId) {
		return new ResourceNotFoundException("Meter " + meterId + " was not found.");
	}

	private static TenantTenancyView toTenantView(ActiveTenancy t, Meter m) {
		TenantMeterView meter = m == null ? null
				: new TenantMeterView(m.getId(), m.getSerialNumber(), m.getStatus().name(), m.getCreditBalanceWh());
		return new TenantTenancyView(t.tenancyId(), t.buildingId(), t.buildingName(), t.unitId(), t.unitLabel(),
				t.startsOn(), meter);
	}

	private static MeterView toView(Meter m) {
		return new MeterView(m.getId(), m.getSerialNumber(), m.getGatewayType().name(), m.getUnitId(),
				m.getStatus().name(), m.getLastRegisterWh(), m.getLastReadingAt(), m.getCreditBalanceWh(),
				m.getLowCreditThresholdWh(), m.getCreatedAt());
	}

}
