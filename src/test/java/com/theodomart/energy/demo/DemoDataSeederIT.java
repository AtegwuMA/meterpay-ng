package com.theodomart.energy.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.identity.service.IdentityService;
import com.theodomart.energy.identity.service.RegisterCommand;
import com.theodomart.energy.ledger.service.LedgerService;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.meter.service.TenantTenancyView;
import com.theodomart.energy.property.service.PropertyService;
import com.theodomart.energy.property.service.TenancyService;
import com.theodomart.energy.tariff.service.TariffService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Rolled back, because the demo accounts have fixed emails and the tests share one database. */
@Transactional
class DemoDataSeederIT extends IntegrationTest {

	private final ApplicationContext context;

	private final IdentityService identity;

	private final PropertyService properties;

	private final TenancyService tenancies;

	private final TariffService tariffs;

	private final MeterService meters;

	private final LedgerService ledger;

	private final PlatformTransactionManager manager;

	private final JdbcTemplate jdbc;

	@Autowired
	DemoDataSeederIT(ApplicationContext context, IdentityService identity, PropertyService properties,
			TenancyService tenancies, TariffService tariffs, MeterService meters, LedgerService ledger,
			PlatformTransactionManager manager, JdbcTemplate jdbc) {
		this.context = context;
		this.identity = identity;
		this.properties = properties;
		this.tenancies = tenancies;
		this.tariffs = tariffs;
		this.meters = meters;
		this.ledger = ledger;
		this.manager = manager;
		this.jdbc = jdbc;
	}

	/** Its password is in the README, so it must never run anywhere else. */
	@Test
	void itExistsOnlyInTheLocalProfile() {
		assertThat(DemoDataSeeder.class.getAnnotation(Profile.class).value()).containsExactly("local");
		assertThat(context.getBeanNamesForType(DemoDataSeeder.class)).as("in the test profile").isEmpty();
	}

	@Test
	void theLandlordHasAPricedBuildingWithThreeLetAndMeteredUnits() {
		seeder(tenancies).run(null);

		UUID landlord = idOf(DemoDataSeeder.LANDLORD_EMAIL);
		var buildings = properties.listBuildings(landlord, 0, 10).getContent();
		assertThat(buildings).hasSize(1);
		UUID building = buildings.getFirst().id();
		assertThat(properties.listAllUnits(landlord, building)).extracting(unit -> unit.label())
			.containsExactly("Flat 1", "Flat 2", "Flat 3");
		assertThat(tariffs.listVersions(landlord, building, 0, 10).getContent()).singleElement()
			.satisfies(version -> assertThat(version.rateKoboPerKwh()).isEqualTo(DemoDataSeeder.RATE_KOBO_PER_KWH));
		for (DemoDataSeeder.DemoTenant tenant : DemoDataSeeder.TENANTS) {
			UUID id = idOf(tenant.email());
			assertThat(meters.listTenancies(id)).extracting(TenantTenancyView::unitLabel,
					tenancy -> tenancy.meter().serialNumber())
				.containsExactly(tuple(tenant.unit(), tenant.meterSerial()));
			assertThat(ledger.wallet(id).balanceKobo()).as("no money from nowhere").isZero();
		}
	}

	@Test
	void everyoneCanSignInWithThePublishedPassword() {
		seeder(tenancies).run(null);

		assertThat(identity.login(DemoDataSeeder.LANDLORD_EMAIL, DemoDataSeeder.PASSWORD)).isNotNull();
		for (DemoDataSeeder.DemoTenant tenant : DemoDataSeeder.TENANTS) {
			assertThat(identity.login(tenant.email(), DemoDataSeeder.PASSWORD)).isNotNull();
		}
	}

	@Test
	void aRestartAddsNothing() {
		seeder(tenancies).run(null);
		seeder(tenancies).run(null);

		assertThat(demoUsers()).isEqualTo(4);
	}

	// The next two are about the seeder's own transaction, so there must not be one around it.

	@Test
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	void aSeedThatFailsHalfWayLeavesNothing() {
		TenancyService broken = mock();
		doThrow(new IllegalStateException("stopped half way")).when(broken).createInvite(any(), any());

		assertThatThrownBy(() -> seeder(broken).run(null)).hasMessage("stopped half way");

		assertThat(demoUsers()).isZero();
	}

	@Test
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	void aPhoneNumberAlreadyTakenSkipsItAllAndStillStarts() {
		String email = "early-" + UUID.randomUUID() + "@example.com";
		UUID early = identity.registerLandlord(
				new RegisterCommand(email, DemoDataSeeder.TENANTS.getLast().phone(), "correct-horse-battery", "Ada Obi"))
			.id();
		try {
			seeder(tenancies).run(null);

			assertThat(demoUsers()).isZero();
		}
		finally {
			// The number goes back, so the other tests can seed.
			jdbc.update("UPDATE users SET phone = ? WHERE id = ?", "+2348000000199", early);
		}
	}

	private DemoDataSeeder seeder(TenancyService invites) {
		return new DemoDataSeeder(identity, properties, invites, tariffs, meters, manager);
	}

	private int demoUsers() {
		return jdbc.queryForObject("SELECT count(*) FROM users WHERE email LIKE '%@demo.meterpay'", Integer.class);
	}

	private UUID idOf(String email) {
		return jdbc.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, email);
	}

}
