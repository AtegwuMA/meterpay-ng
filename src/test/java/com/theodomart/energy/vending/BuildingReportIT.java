package com.theodomart.energy.vending;

import static com.theodomart.energy.vending.PurchaseScenario.authorised;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.gateway.service.MeterReading;
import com.theodomart.energy.ledger.service.LedgerService;
import com.theodomart.energy.telemetry.service.ReadingIngestionService;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** The reports against real purchases, readings, a replacement and a refund (DESIGN 17.19, M8-03). */
class BuildingReportIT extends DeviceCommandIntegrationTest {

	private static final ZoneId LAGOS = ZoneId.of("Africa/Lagos");

	private final MockMvc mvc;

	private final JdbcTemplate jdbc;

	private final LedgerService ledger;

	private final ReadingIngestionService readings;

	private PurchaseScenario s;

	private UUID meter;

	@Autowired
	BuildingReportIT(MockMvc mvc, JdbcTemplate jdbc, LedgerService ledger, ReadingIngestionService readings) {
		this.mvc = mvc;
		this.jdbc = jdbc;
		this.ledger = ledger;
		this.readings = readings;
	}

	@BeforeEach
	void aTenantWithMoney() throws Exception {
		s = new PurchaseScenario(mvc, ledger);
		s.priced();
		s.fund(1_000_000);
		meter = UUID.fromString(s.meter);
	}

	@Test
	void theReportsAddUpToTheLedgerAcrossAReplacementAndARefund() throws Exception {
		String neighbourUnit = s.newUnit("Flat 2");
		String neighbourMeter = s.installedMeter(neighbourUnit);
		String neighbour = s.tenantOf(neighbourUnit);
		s.newUnit("Flat 3");
		s.buy(s.tenant, s.meter, "buy-1", 200_000).andExpect(status().isCreated());
		readings.ingest(reading(meter, 10_000, 120, true));
		readings.ingest(reading(meter, 11_000, 100, true));
		UUID replacement = UUID.fromString(JsonPath.read(mvc
			.perform(authorised(post("/api/v1/meters/" + meter + "/replace"), s.landlord)
				.content("{\"serialNumber\": \"REP-%s\", \"gatewayType\": \"SIMULATED\"}"
					.formatted(UUID.randomUUID().toString().substring(0, 18).toUpperCase())))
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString(), "$.meter.id"));
		readings.ingest(reading(replacement, 0, 80, true));
		readings.ingest(reading(replacement, 500, 60, true));
		s.buy(s.tenant, replacement.toString(), "buy-2", 100_000).andExpect(status().isCreated());
		UUID neighbourId = UUID.fromString(JsonPath.read(
				mvc.perform(authorised(get("/api/v1/me"), neighbour)).andReturn().getResponse().getContentAsString(),
				"$.id"));
		s.fund(neighbourId, 300_000);
		s.buy(neighbour, neighbourMeter, "buy-1", 300_000).andExpect(status().isCreated());

		assertThat(revenue(null).read("$.total.revenueKobo", Long.class)).as("before the refund")
			.isEqualTo(landlordBalance());

		mvc.perform(authorised(post("/api/v1/units/" + s.unit + "/tenancy/end"), s.landlord))
			.andExpect(status().isOk());
		await().atMost(Duration.ofSeconds(30))
			.until(() -> jdbc.queryForObject("SELECT count(*) FROM meter_settlements WHERE meter_id = ?", Long.class,
					replacement) == 1);
		readings.ingest(reading(replacement, 500, 0, false));

		DocumentContext revenue = revenue(null);
		assertThat(revenue.read("$.units[*].label", String[].class)).containsExactly("Flat 1", "Flat 2", "Flat 3");
		assertThat(revenue.read("$.units[0].revenue.purchases", Long.class)).as("both meters").isEqualTo(2);
		assertThat(revenue.read("$.units[0].revenue.grossKobo", Long.class)).isEqualTo(300_000);
		assertThat(revenue.read("$.units[0].revenue.refundedKobo", Long.class)).isPositive();
		assertThat(revenue.read("$.units[1].revenue.refundedKobo", Long.class)).isZero();
		assertThat(revenue.read("$.units[2].revenue.purchases", Long.class)).isZero();
		assertThat(revenue.read("$.total.grossKobo", Long.class)).isEqualTo(600_000);
		// The landlord has one building, so its report is the whole of their revenue account, to the kobo.
		assertThat(revenue.read("$.total.revenueKobo", Long.class)).isEqualTo(landlordBalance());

		DocumentContext consumption = read("consumption", null);
		assertThat(consumption.read("$.consumedWh", Long.class)).as("carried and refunded credit is not consumption")
			.isEqualTo(1_500);
		assertThat(consumption.read("$.units[0].consumedWh", Long.class)).isEqualTo(1_500);
		assertThat(consumption.read("$.units[2].consumedWh", Long.class)).isZero();
	}

	@Test
	void aMonthRunsFromMidnightToMidnightInLagos() throws Exception {
		YearMonth last = YearMonth.now(LAGOS).minusMonths(1);
		Instant start = last.atDay(1).atStartOfDay(LAGOS).toInstant();
		Instant end = last.plusMonths(1).atDay(1).atStartOfDay(LAGOS).toInstant();
		consumed(1, start.minus(1, ChronoUnit.MICROS));
		consumed(10, start);
		consumed(100, end.minus(1, ChronoUnit.MICROS));
		consumed(1_000, end);
		s.buy(s.tenant, s.meter, "buy-1", 100_000).andExpect(status().isCreated());
		s.buy(s.tenant, s.meter, "buy-2", 200_000).andExpect(status().isCreated());
		jdbc.update("UPDATE energy_purchases SET created_at = ? WHERE meter_id = ? AND amount_kobo = 100000",
				Timestamp.from(end.minus(1, ChronoUnit.MICROS)), meter);

		DocumentContext consumption = read("consumption", last.toString());
		assertThat(consumption.read("$.period", String.class)).isEqualTo(last.toString());
		assertThat(consumption.read("$.from", String.class)).isEqualTo(start.toString());
		assertThat(consumption.read("$.consumedWh", Long.class)).isEqualTo(110);
		assertThat(read("consumption", last.minusMonths(1).toString()).read("$.consumedWh", Long.class)).isEqualTo(1);
		assertThat(read("consumption", null).read("$.consumedWh", Long.class)).isEqualTo(1_000);
		assertThat(revenue(last.toString()).read("$.total.grossKobo", Long.class)).isEqualTo(100_000);
		assertThat(revenue(null).read("$.total.grossKobo", Long.class)).isEqualTo(200_000);
	}

	@Test
	void aBuildingWithNoUnitsHasAnEmptyReport() throws Exception {
		String empty = PurchaseScenario.idOf(mvc.perform(authorised(post("/api/v1/buildings"), s.landlord).content("""
				{"name": "Empty Court", "address": "14 Allen Avenue", "state": "Lagos", "lga": "Ikeja"}
				""")).andExpect(status().isCreated()));

		for (String report : new String[] { "consumption", "revenue" }) {
			report(s.landlord, empty, report, null).andExpect(status().isOk())
				.andExpect(jsonPath("$.units.length()").value(0));
		}
	}

	@Test
	void onlyTheOwnerSeesThemAndOnlyForARealMonth() throws Exception {
		String stranger = new PurchaseScenario(mvc, ledger).landlord;
		for (String report : new String[] { "consumption", "revenue" }) {
			report(stranger, s.building, report, null).andExpect(status().isNotFound());
			report(s.tenant, s.building, report, null).andExpect(status().isForbidden());
			for (String bad : new String[] { "december", "2026-13", "2099-01", "2019-12" }) {
				report(s.landlord, s.building, report, bad).andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
			}
		}
	}

	/** Written directly, because the app always dates an entry now. */
	private void consumed(long wh, Instant at) {
		jdbc.update("""
				INSERT INTO meter_credit_entries (id, meter_id, type, delta_wh, balance_after_wh, reference_id, created_at)
				VALUES (gen_random_uuid(), ?, 'CONSUMPTION', ?, 0, gen_random_uuid(), ?)
				""", meter, -wh, Timestamp.from(at));
	}

	private long landlordBalance() {
		return jdbc.queryForObject("""
				SELECT a.balance_kobo FROM ledger_accounts a JOIN buildings b ON b.landlord_id = a.owner_id
				WHERE a.type = 'LANDLORD_REVENUE' AND b.id = ?::uuid
				""", Long.class, s.building);
	}

	private DocumentContext revenue(String period) throws Exception {
		return read("revenue", period);
	}

	private DocumentContext read(String report, String period) throws Exception {
		return JsonPath.parse(report(s.landlord, s.building, report, period).andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString());
	}

	private ResultActions report(String token, String building, String report, String period) throws Exception {
		String query = period == null ? "" : "?period=" + period;
		return mvc.perform(authorised(get("/api/v1/reports/buildings/" + building + "/" + report + query), token));
	}

	private static MeterReading reading(UUID meter, long registerWh, long secondsAgo, boolean relayClosed) {
		return new MeterReading(meter, registerWh, 2_300, relayClosed ? 400 : 0, relayClosed,
				Instant.now().minusSeconds(secondsAgo).truncatedTo(ChronoUnit.MILLIS));
	}

}
