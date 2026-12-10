package com.theodomart.energy.demo;

import com.theodomart.energy.identity.service.DuplicateAccountException;
import com.theodomart.energy.identity.service.IdentityService;
import com.theodomart.energy.identity.service.RegisterCommand;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.meter.service.RegisterMeterCommand;
import com.theodomart.energy.property.service.BuildingDetails;
import com.theodomart.energy.property.service.PropertyService;
import com.theodomart.energy.property.service.TenancyService;
import com.theodomart.energy.tariff.service.NewTariffVersion;
import com.theodomart.energy.tariff.service.TariffService;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Something to look at on a first local run (DESIGN 14): a landlord with a priced building, three let units and a
 * simulated meter on each. Only in the {@code local} profile, because the password is public.
 * <p>
 * It goes through the same services as the API, so the demo data has its ledger accounts, audit records and events like
 * any other. Wallets start empty: money only ever enters through a payment.
 */
@Component
@Profile("local")
public class DemoDataSeeder implements ApplicationRunner {

	/** In the README, for anyone to sign in with. */
	static final String PASSWORD = "meterpay-demo";

	static final String LANDLORD_EMAIL = "landlord@demo.meterpay";

	static final long RATE_KOBO_PER_KWH = 22_500;

	// 0800 is for toll-free numbers, so none of these is anybody's phone.
	static final List<DemoTenant> TENANTS = List.of(
			new DemoTenant("Flat 1", "tenant1@demo.meterpay", "08000000101", "Tolu Adebayo", "DEMO-0001"),
			new DemoTenant("Flat 2", "tenant2@demo.meterpay", "08000000102", "Chidi Okafor", "DEMO-0002"),
			new DemoTenant("Flat 3", "tenant3@demo.meterpay", "08000000103", "Amina Bello", "DEMO-0003"));

	private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

	private final IdentityService identity;

	private final PropertyService properties;

	private final TenancyService tenancies;

	private final TariffService tariffs;

	private final MeterService meters;

	private final TransactionTemplate transactions;

	public DemoDataSeeder(IdentityService identity, PropertyService properties, TenancyService tenancies,
			TariffService tariffs, MeterService meters, PlatformTransactionManager transactionManager) {
		this.identity = identity;
		this.properties = properties;
		this.tenancies = tenancies;
		this.tariffs = tariffs;
		this.meters = meters;
		this.transactions = new TransactionTemplate(transactionManager);
	}

	@Override
	public void run(ApplicationArguments args) {
		// Only to keep an ordinary restart quiet. The UNIQUE constraints are what stop a second copy.
		if (identity.isRegistered(LANDLORD_EMAIL)) {
			log.info("Demo data skipped: it is already there");
			return;
		}
		try {
			// One transaction, so a start that is cut short leaves nothing and the next one tries again.
			transactions.executeWithoutResult(status -> seed());
			log.info("Demo data created: landlord={} tenants={}. The password is in the README", LANDLORD_EMAIL,
					TENANTS.size());
		}
		catch (DuplicateAccountException ex) {
			log.warn("Demo data skipped: another account has one of its emails or phone numbers");
		}
	}

	private void seed() {
		UUID landlord = identity
			.registerLandlord(new RegisterCommand(LANDLORD_EMAIL, "08000000100", PASSWORD, "Ngozi Eze"))
			.id();
		UUID building = properties
			.createBuilding(landlord, new BuildingDetails("Palm Court", "12 Admiralty Way, Lekki", "Lagos", "Eti-Osa"))
			.id();
		tariffs.addVersion(landlord, building, new NewTariffVersion(RATE_KOBO_PER_KWH, null, "Standard"));
		for (DemoTenant tenant : TENANTS) {
			UUID unit = properties.addUnit(landlord, building, tenant.unit()).id();
			UUID meter = meters
				.register(landlord, new RegisterMeterCommand(tenant.meterSerial(), "SIMULATED", null, null))
				.id();
			meters.assignToUnit(landlord, meter, unit);
			String code = tenancies.createInvite(landlord, unit).code();
			identity.registerTenant(new RegisterCommand(tenant.email(), tenant.phone(), PASSWORD, tenant.fullName()),
					code);
		}
	}

	record DemoTenant(String unit, String email, String phone, String fullName, String meterSerial) {
	}

}
