package com.theodomart.energy.tariff.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.theodomart.energy.audit.service.AuditRecord;
import com.theodomart.energy.audit.service.AuditService;
import com.theodomart.energy.common.error.IllegalStateTransitionException;
import com.theodomart.energy.common.error.ResourceNotFoundException;
import com.theodomart.energy.security.service.OwnershipService;
import com.theodomart.energy.tariff.config.TariffProperties;
import com.theodomart.energy.tariff.domain.TariffPlan;
import com.theodomart.energy.tariff.domain.TariffVersion;
import com.theodomart.energy.tariff.domain.TaxRate;
import com.theodomart.energy.tariff.repository.TariffPlanRepository;
import com.theodomart.energy.tariff.repository.TariffVersionRepository;
import com.theodomart.energy.tariff.repository.TaxRateRepository;
import com.theodomart.energy.tariff.service.ActivePricing;
import com.theodomart.energy.tariff.service.TariffVersionView;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** The real clock cannot be stopped either side of midnight in an integration test, so these use a scripted one. */
class TariffServiceImplTest {

	private static final Instant BEFORE_MIDNIGHT = Instant.parse("2026-12-31T22:59:59.999999Z");

	private static final Instant AFTER_MIDNIGHT = Instant.parse("2026-12-31T23:00:00Z");

	private final UUID buildingId = UUID.randomUUID();

	private final UUID planId = UUID.randomUUID();

	private final TariffPlanRepository plans = mock();

	private final TariffVersionRepository versions = mock();

	private final TaxRateRepository taxRates = mock();

	private final Clock clock = mock();

	private final TariffPlan plan = mock();

	private final AuditService audit = mock();

	private final TariffCache cache = mock();

	private final TariffServiceImpl service = new TariffServiceImpl(plans, versions, taxRates,
			mock(OwnershipService.class), new TariffProperties(200), audit, cache, clock);

	@BeforeEach
	void buildingWithAPlan() {
		when(cache.find(any(), any())).thenReturn(Optional.empty());
		when(clock.instant()).thenReturn(BEFORE_MIDNIGHT, AFTER_MIDNIGHT);
		when(plan.getId()).thenReturn(planId);
		when(plan.getBuildingId()).thenReturn(buildingId);
		when(plan.getName()).thenReturn("Standard");
		when(plans.findByBuildingId(buildingId)).thenReturn(Optional.of(plan));
	}

	@Test
	void priceAndVatAreBothReadAtTheSameMoment() {
		TariffVersion version = TariffVersion.create(planId, 22_500, 200, null, BEFORE_MIDNIGHT);
		when(versions.findFirstByPlanIdAndWithdrawnAtIsNullAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(planId, BEFORE_MIDNIGHT))
			.thenReturn(Optional.of(version));
		vatInForceAt(BEFORE_MIDNIGHT, 750);

		ActivePricing pricing = service.findActivePricing(buildingId).orElseThrow();

		assertThat(pricing.vatBasisPoints()).isEqualTo(750);
		assertThat(pricing.version().id()).isEqualTo(version.getId());
		assertThat(pricing.version().active()).isTrue();
		verify(taxRates, never()).findFirstByEffectiveFromLessThanEqualOrderByEffectiveFromDesc(AFTER_MIDNIGHT);
		verify(clock).instant();
	}

	@Test
	void aCachedPriceNeedsNoTariffQueryButStillTheVatRate() {
		TariffVersionView cached = new TariffVersionView(UUID.randomUUID(), buildingId, "Standard", 22_500, 200,
				BEFORE_MIDNIGHT, true, BEFORE_MIDNIGHT, null);
		when(cache.find(buildingId, BEFORE_MIDNIGHT)).thenReturn(Optional.of(cached));
		vatInForceAt(BEFORE_MIDNIGHT, 750);

		assertThat(service.findActivePricing(buildingId)).contains(new ActivePricing(cached, 750));
		verifyNoInteractions(plans, versions);
		verify(cache, never()).store(any(), any());
	}

	@Test
	void aBuildingWithNoPlanHasNoPricing() {
		when(plans.findByBuildingId(buildingId)).thenReturn(Optional.empty());

		assertThat(service.findActivePricing(buildingId)).isEmpty();
		verifyNoInteractions(taxRates);
	}

	@Test
	void aBuildingWithOnlyAFutureVersionHasNoPricing() {
		when(versions.findFirstByPlanIdAndWithdrawnAtIsNullAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(any(), any()))
			.thenReturn(Optional.empty());

		assertThat(service.findActivePricing(buildingId)).isEmpty();
		verifyNoInteractions(taxRates);
	}

	@Test
	void missingVatRateFailsInsteadOfPricingWithoutTax() {
		when(versions.findFirstByPlanIdAndWithdrawnAtIsNullAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(any(), any()))
			.thenReturn(Optional.of(TariffVersion.create(planId, 22_500, 200, null, BEFORE_MIDNIGHT)));
		when(taxRates.findFirstByEffectiveFromLessThanEqualOrderByEffectiveFromDesc(any())).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.findActivePricing(buildingId)).isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("VAT");
	}

	/**
	 * The audit lock is taken before the guarded UPDATE, and the time it compares with is read after: a withdrawal
	 * kept waiting for the lock is judged at the moment it actually runs, not when it was asked.
	 */
	@Test
	void aWithdrawalIsAuditedFirstAndJudgedAtTheMomentItRuns() {
		Instant start = AFTER_MIDNIGHT.plusSeconds(3_600);
		TariffVersion scheduled = version(planId, start, null);
		TariffVersion withdrawn = version(planId, start, BEFORE_MIDNIGHT);
		when(versions.findById(scheduled.getId())).thenReturn(Optional.of(scheduled), Optional.of(withdrawn));
		when(versions.withdraw(scheduled.getId(), BEFORE_MIDNIGHT)).thenReturn(1);

		var view = service.withdrawVersion(UUID.randomUUID(), buildingId, scheduled.getId());

		assertThat(view.withdrawnAt()).isEqualTo(BEFORE_MIDNIGHT);
		assertThat(view.active()).isFalse();
		InOrder order = inOrder(audit, clock, versions);
		order.verify(audit).record(any(AuditRecord.class));
		order.verify(clock).instant();
		order.verify(versions).withdraw(scheduled.getId(), BEFORE_MIDNIGHT);
	}

	@Test
	void theRecordNamesTheVersionItsBuildingAndItsStart() {
		UUID landlord = UUID.randomUUID();
		Instant start = AFTER_MIDNIGHT.plusSeconds(3_600);
		TariffVersion scheduled = version(planId, start, null);
		when(versions.findById(scheduled.getId())).thenReturn(Optional.of(scheduled));
		when(versions.withdraw(any(), any())).thenReturn(1);

		service.withdrawVersion(landlord, buildingId, scheduled.getId());

		verify(audit).record(new AuditRecord(landlord, "TARIFF_VERSION_WITHDRAWN", "TARIFF_VERSION", scheduled.getId(),
				Map.of("buildingId", buildingId, "effectiveFrom", start.toString())));
	}

	@Test
	void aVersionOfAnotherBuildingIsNotFound() {
		TariffVersion elsewhere = version(UUID.randomUUID(), AFTER_MIDNIGHT, null);
		when(versions.findById(elsewhere.getId())).thenReturn(Optional.of(elsewhere));

		assertThatThrownBy(() -> service.withdrawVersion(UUID.randomUUID(), buildingId, elsewhere.getId()))
			.isInstanceOf(ResourceNotFoundException.class);
		verifyNoInteractions(audit);
		verify(versions, never()).withdraw(any(), any());
	}

	@Test
	void aBuildingWithNoPlanHasNoVersionToWithdraw() {
		when(plans.findByBuildingId(buildingId)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.withdrawVersion(UUID.randomUUID(), buildingId, UUID.randomUUID()))
			.isInstanceOf(ResourceNotFoundException.class);
	}

	@Test
	void aStartedVersionCannotBeWithdrawn() {
		TariffVersion started = version(planId, BEFORE_MIDNIGHT, null);
		when(versions.findById(started.getId())).thenReturn(Optional.of(started));

		assertThatThrownBy(() -> service.withdrawVersion(UUID.randomUUID(), buildingId, started.getId()))
			.isInstanceOf(IllegalStateTransitionException.class)
			.hasMessageContaining("has started");
	}

	@Test
	void aVersionWithdrawnAlreadyIsSaidToBe() {
		TariffVersion standing = version(planId, AFTER_MIDNIGHT, null);
		TariffVersion withdrawnMeanwhile = version(planId, AFTER_MIDNIGHT, BEFORE_MIDNIGHT);
		when(versions.findById(standing.getId())).thenReturn(Optional.of(standing), Optional.of(withdrawnMeanwhile));

		assertThatThrownBy(() -> service.withdrawVersion(UUID.randomUUID(), buildingId, standing.getId()))
			.isInstanceOf(IllegalStateTransitionException.class)
			.hasMessageContaining("already withdrawn");
	}

	private static TariffVersion version(UUID plan, Instant effectiveFrom, Instant withdrawnAt) {
		TariffVersion version = mock();
		UUID id = UUID.nameUUIDFromBytes((plan + "" + effectiveFrom).getBytes());
		when(version.getId()).thenReturn(id);
		when(version.getPlanId()).thenReturn(plan);
		when(version.getEffectiveFrom()).thenReturn(effectiveFrom);
		when(version.getCreatedAt()).thenReturn(BEFORE_MIDNIGHT);
		when(version.getWithdrawnAt()).thenReturn(withdrawnAt);
		return version;
	}

	private void vatInForceAt(Instant at, int basisPoints) {
		TaxRate rate = mock();
		when(rate.getVatBasisPoints()).thenReturn(basisPoints);
		when(taxRates.findFirstByEffectiveFromLessThanEqualOrderByEffectiveFromDesc(at)).thenReturn(Optional.of(rate));
	}

}
