package com.theodomart.energy.property.serviceImpl;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.theodomart.energy.audit.service.AuditService;
import com.theodomart.energy.common.error.DuplicateResourceException;
import com.theodomart.energy.outbox.service.OutboxWriter;
import com.theodomart.energy.property.domain.InviteCode;
import com.theodomart.energy.property.domain.TenantInvite;
import com.theodomart.energy.property.repository.TenancyRepository;
import com.theodomart.energy.property.repository.TenantInviteRepository;
import com.theodomart.energy.property.service.UnitOccupiedException;
import com.theodomart.energy.security.service.OwnershipService;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

/** Races the database settles, which an integration test cannot time reliably. The rest is in the ITs. */
class TenancyServiceImplTest {

	private static final Instant NOW = Instant.parse("2026-12-10T10:00:00Z");

	private final TenantInviteRepository invites = mock();

	private final TenancyRepository tenancies = mock();

	private final AuditService audit = mock();

	private final TenancyServiceImpl service = new TenancyServiceImpl(invites, tenancies, mock(OwnershipService.class),
			mock(OutboxWriter.class), audit, Clock.fixed(NOW, ZoneOffset.UTC));

	private final UUID landlord = UUID.randomUUID();

	private final UUID unit = UUID.randomUUID();

	private final UUID tenant = UUID.randomUUID();

	@Test
	void theLoserOfTwoInvitesAtOnceIsToldToTryAgain() {
		when(invites.saveAndFlush(any())).thenThrow(violationOf("uk_tenant_invites_one_open_per_unit"));

		assertThatThrownBy(() -> service.createInvite(landlord, unit)).isInstanceOf(DuplicateResourceException.class)
			.hasMessageContaining("Try again");
		verifyNoInteractions(audit);
	}

	@Test
	void theLoserOfTwoTenantsAtOnceIsToldTheUnitIsTaken() {
		String code = anOpenInvite();
		when(tenancies.saveAndFlush(any())).thenThrow(violationOf("uk_tenancies_one_active_per_unit"));

		assertThatThrownBy(() -> service.redeemInvite(code, tenant)).isInstanceOf(UnitOccupiedException.class);
		verifyNoInteractions(audit);
	}

	/** A broken rule nobody foresaw is a bug to see in the logs, not a conflict to blame on the caller. */
	@Test
	void anyOtherDatabaseRefusalIsNotDisguised() {
		DataIntegrityViolationException unforeseen = violationOf("fk_something_else");
		String code = anOpenInvite();
		when(invites.saveAndFlush(any())).thenThrow(unforeseen);
		when(tenancies.saveAndFlush(any())).thenThrow(unforeseen);

		assertThatThrownBy(() -> service.createInvite(landlord, unit)).isSameAs(unforeseen);
		assertThatThrownBy(() -> service.redeemInvite(code, tenant)).isSameAs(unforeseen);
	}

	private String anOpenInvite() {
		String code = InviteCode.generate();
		when(invites.findByCodeHashForUpdate(InviteCode.hash(code))).thenReturn(
				Optional.of(TenantInvite.create(unit, InviteCode.hash(code), landlord, NOW, Duration.ofDays(7))));
		return code;
	}

	private static DataIntegrityViolationException violationOf(String constraint) {
		return new DataIntegrityViolationException("refused",
				new ConstraintViolationException("refused", new SQLException(), constraint));
	}

}
