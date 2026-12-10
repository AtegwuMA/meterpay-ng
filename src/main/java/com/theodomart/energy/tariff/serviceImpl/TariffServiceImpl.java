package com.theodomart.energy.tariff.serviceImpl;

import com.theodomart.energy.audit.service.AuditRecord;
import com.theodomart.energy.audit.service.AuditService;
import com.theodomart.energy.common.error.DuplicateResourceException;
import com.theodomart.energy.common.error.IllegalStateTransitionException;
import com.theodomart.energy.common.error.InvalidRequestException;
import com.theodomart.energy.common.error.ResourceNotFoundException;
import com.theodomart.energy.common.persistence.ConstraintViolations;
import com.theodomart.energy.security.service.OwnershipService;
import com.theodomart.energy.tariff.config.TariffProperties;
import com.theodomart.energy.tariff.domain.TariffPlan;
import com.theodomart.energy.tariff.domain.TariffVersion;
import com.theodomart.energy.tariff.repository.TariffPlanRepository;
import com.theodomart.energy.tariff.repository.TariffVersionRepository;
import com.theodomart.energy.tariff.repository.TaxRateRepository;
import com.theodomart.energy.tariff.service.ActivePricing;
import com.theodomart.energy.tariff.service.NewTariffVersion;
import com.theodomart.energy.tariff.service.TariffService;
import com.theodomart.energy.tariff.service.TariffVersionView;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TariffServiceImpl implements TariffService {

	private static final Logger log = LoggerFactory.getLogger(TariffServiceImpl.class);

	// Then newest created: a withdrawn version and its replacement can share a start time.
	private static final Sort NEWEST_FIRST = Sort.by(Sort.Direction.DESC, "effectiveFrom", "createdAt");

	/** Twice the life of a cache entry, so a clock a little off still cannot miss a price that starts during it. */
	private static final Duration UPCOMING = TariffCache.TTL.multipliedBy(2);

	private final TariffPlanRepository plans;

	private final TariffVersionRepository versions;

	private final TaxRateRepository taxRates;

	private final OwnershipService ownership;

	private final TariffProperties properties;

	private final AuditService audit;

	private final TariffCache cache;

	private final Clock clock;

	public TariffServiceImpl(TariffPlanRepository plans, TariffVersionRepository versions, TaxRateRepository taxRates,
			OwnershipService ownership, TariffProperties properties, AuditService audit, TariffCache cache,
			Clock clock) {
		this.cache = cache;
		this.audit = audit;
		this.plans = plans;
		this.versions = versions;
		this.taxRates = taxRates;
		this.ownership = ownership;
		this.properties = properties;
		this.clock = clock;
	}

	@Override
	@Transactional
	public TariffVersionView addVersion(UUID landlordId, UUID buildingId, NewTariffVersion command) {
		ownership.requireBuildingOwner(landlordId, buildingId);
		Instant now = clock.instant();
		plans.insertIfAbsent(UUID.randomUUID(), buildingId, TariffPlan.normaliseName(command.planName()), now);
		TariffPlan plan = plans.findByBuildingId(buildingId).orElseThrow();

		TariffVersion version;
		try {
			version = TariffVersion.create(plan.getId(), command.rateKoboPerKwh(), properties.platformFeeBasisPoints(),
					command.effectiveFrom(), now);
		}
		catch (IllegalArgumentException ex) {
			throw new InvalidRequestException(ex.getMessage() + ".");
		}
		try {
			version = versions.saveAndFlush(version);
		}
		catch (DataIntegrityViolationException ex) {
			if ("uk_tariff_versions_plan_effective_from".equals(ConstraintViolations.constraintName(ex))) {
				throw new DuplicateResourceException("A tariff version already starts at that time.");
			}
			throw ex;
		}
		cache.dropOnCommit(buildingId);
		audit.record(new AuditRecord(landlordId, "TARIFF_VERSION_CREATED", "TARIFF_VERSION", version.getId(),
				Map.of("buildingId", buildingId, "planId", plan.getId(), "rateKoboPerKwh", version.getRateKoboPerKwh(),
						"platformFeeBasisPoints", version.getPlatformFeeBasisPoints(), "effectiveFrom",
						version.getEffectiveFrom().toString())));
		log.info("Tariff version created: versionId={} buildingId={} effectiveFrom={}", version.getId(), buildingId,
				version.getEffectiveFrom());
		return toView(version, plan, activeVersionId(plan, now));
	}

	@Override
	@Transactional(readOnly = true)
	public Page<TariffVersionView> listVersions(UUID landlordId, UUID buildingId, int page, int size) {
		ownership.requireBuildingOwner(landlordId, buildingId);
		PageRequest request = PageRequest.of(page, size, NEWEST_FIRST);
		Optional<TariffPlan> plan = plans.findByBuildingId(buildingId);
		if (plan.isEmpty()) {
			return Page.empty(request);
		}
		UUID activeId = activeVersionId(plan.get(), clock.instant());
		return versions.findByPlanId(plan.get().getId(), request)
			.map(version -> toView(version, plan.get(), activeId));
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<ActivePricing> findActivePricing(UUID buildingId) {
		Instant now = clock.instant();
		return cache.find(buildingId, now)
			.or(() -> loadActiveVersion(buildingId, now))
			.map(version -> new ActivePricing(version, vatBasisPointsAt(now)));
	}

	/** From the database, leaving a copy for the next one who asks. A building without a price is not remembered. */
	private Optional<TariffVersionView> loadActiveVersion(UUID buildingId, Instant now) {
		return plans.findByBuildingId(buildingId).flatMap(plan -> activeVersion(plan, now).map(active -> {
			// Each is marked active, because it is only ever handed out while it is the one in force.
			List<TariffVersionView> views = Stream
				.concat(Stream.of(active), versions.findStarting(plan.getId(), now, now.plus(UPCOMING)).stream())
				.map(version -> toView(version, plan, version.getId()))
				.toList();
			cache.store(buildingId, views);
			return views.getFirst();
		}));
	}

	@Override
	@Transactional
	public TariffVersionView withdrawVersion(UUID landlordId, UUID buildingId, UUID versionId) {
		ownership.requireBuildingOwner(landlordId, buildingId);
		TariffPlan plan = plans.findByBuildingId(buildingId).orElseThrow(() -> versionNotFound(versionId));
		TariffVersion version = versions.findById(versionId)
			.filter(found -> found.getPlanId().equals(plan.getId()))
			.orElseThrow(() -> versionNotFound(versionId));
		// Audited first, against the usual "record last": waiting for the audit lock after the UPDATE could carry the
		// uncommitted withdrawal past the version's start, while purchases still saw it standing. Recorded first, the
		// time is read only once the lock is held, and a refusal below rolls the record back.
		audit.record(new AuditRecord(landlordId, "TARIFF_VERSION_WITHDRAWN", "TARIFF_VERSION", versionId,
				Map.of("buildingId", buildingId, "effectiveFrom", version.getEffectiveFrom().toString())));
		Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
		int changed = versions.withdraw(versionId, now);
		// Read again either way: the UPDATE cleared the persistence context, and only the row as it is now says why
		// nothing changed.
		TariffVersion withdrawn = versions.findById(versionId).orElseThrow();
		if (changed == 0) {
			throw new IllegalStateTransitionException(withdrawn.getWithdrawnAt() != null
					? "This tariff version is already withdrawn."
					: "This tariff version has started. Add a newer version to change the price.");
		}
		cache.dropOnCommit(buildingId);
		log.info("Tariff version withdrawn: versionId={} buildingId={} effectiveFrom={}", versionId, buildingId,
				withdrawn.getEffectiveFrom());
		return toView(withdrawn, plan, activeVersionId(plan, now));
	}

	private static ResourceNotFoundException versionNotFound(UUID versionId) {
		return new ResourceNotFoundException("Tariff version " + versionId + " not found.");
	}

	private int vatBasisPointsAt(Instant at) {
		return taxRates.findFirstByEffectiveFromLessThanEqualOrderByEffectiveFromDesc(at)
			.orElseThrow(() -> new IllegalStateException("No VAT rate is in force at " + at))
			.getVatBasisPoints();
	}

	private UUID activeVersionId(TariffPlan plan, Instant at) {
		return activeVersion(plan, at).map(TariffVersion::getId).orElse(null);
	}

	private Optional<TariffVersion> activeVersion(TariffPlan plan, Instant at) {
		return versions.findFirstByPlanIdAndWithdrawnAtIsNullAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(plan.getId(),
				at);
	}

	private static TariffVersionView toView(TariffVersion v, TariffPlan plan, UUID activeId) {
		return new TariffVersionView(v.getId(), plan.getBuildingId(), plan.getName(), v.getRateKoboPerKwh(),
				v.getPlatformFeeBasisPoints(), v.getEffectiveFrom(), v.getId().equals(activeId), v.getCreatedAt(),
				v.getWithdrawnAt());
	}

}
