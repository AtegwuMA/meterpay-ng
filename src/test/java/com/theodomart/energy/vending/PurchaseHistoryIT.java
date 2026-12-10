package com.theodomart.energy.vending;

import static com.theodomart.energy.vending.PurchaseScenario.authorised;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.ledger.service.LedgerService;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@AutoConfigureMockMvc
class PurchaseHistoryIT extends IntegrationTest {

	private final MockMvc mvc;

	private final LedgerService ledger;

	private final JdbcTemplate jdbc;

	private PurchaseScenario s;

	@Autowired
	PurchaseHistoryIT(MockMvc mvc, LedgerService ledger, JdbcTemplate jdbc) {
		this.mvc = mvc;
		this.ledger = ledger;
		this.jdbc = jdbc;
	}

	@BeforeEach
	void aTenantWithMoney() throws Exception {
		s = new PurchaseScenario(mvc, ledger);
		s.priced();
		s.fund(1_000_000);
	}

	@Test
	void theLandlordAndTheTenantSeeTheSameReceiptsNewestFirstInPages() throws Exception {
		String receipt = s.buy(s.tenant, s.meter, "buy-1", 100_000).andReturn().getResponse().getContentAsString();
		s.buy(s.tenant, s.meter, "buy-2", 200_000).andExpect(status().isCreated());
		s.buy(s.tenant, s.meter, "buy-3", 300_000).andExpect(status().isCreated());
		// Another unit's purchase must never show.
		String neighbourUnit = s.newUnit("Flat 2");
		String neighbour = s.tenantOf(neighbourUnit);
		s.fund(idOf(neighbour), 100_000);
		s.buy(neighbour, s.installedMeter(neighbourUnit), "buy-1", 100_000).andExpect(status().isCreated());

		for (String token : new String[] { s.landlord, s.tenant }) {
			history(token, s.meter, "?size=2").andExpect(status().isOk())
				.andExpect(jsonPath("$.totalElements").value(3))
				.andExpect(jsonPath("$.content[*].amountKobo", contains(300_000, 200_000)));
			String last = history(token, s.meter, "?size=2&page=1").andReturn().getResponse().getContentAsString();
			assertThat(withoutStatus(JsonPath.read(last, "$.content[0]")))
				.isEqualTo(withoutStatus(JsonPath.read(receipt, "$")));
		}
	}

	@Test
	void aNewTenantSeesNothingOfTheLastOneButTheLandlordSeesBoth() throws Exception {
		s.buy(s.tenant, s.meter, "buy-1", 100_000).andExpect(status().isCreated());
		mvc.perform(authorised(post("/api/v1/units/" + s.unit + "/tenancy/end"), s.landlord))
			.andExpect(status().isOk());
		String next = s.tenantOf(s.unit);

		history(next, s.meter, "").andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
		history(s.tenant, s.meter, "").andExpect(status().isNotFound());

		s.fund(idOf(next), 200_000);
		s.buy(next, s.meter, "buy-1", 200_000).andExpect(status().isCreated());
		history(next, s.meter, "").andExpect(jsonPath("$.content[*].amountKobo", contains(200_000)));
		history(s.landlord, s.meter, "").andExpect(jsonPath("$.content[*].amountKobo", contains(200_000, 100_000)));
	}

	@Test
	void purchasesOnAReplacedMeterStayInTheHistory() throws Exception {
		s.buy(s.tenant, s.meter, "buy-1", 100_000).andExpect(status().isCreated());
		String replacement = JsonPath.read(mvc
			.perform(authorised(post("/api/v1/meters/" + s.meter + "/replace"), s.landlord)
				.content("{\"serialNumber\": \"REP-%s\", \"gatewayType\": \"SIMULATED\"}"
					.formatted(UUID.randomUUID().toString().substring(0, 18).toUpperCase())))
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString(), "$.meter.id");
		s.buy(s.tenant, replacement, "buy-2", 200_000).andExpect(status().isCreated());

		for (String token : new String[] { s.landlord, s.tenant }) {
			history(token, replacement, "").andExpect(status().isOk())
				.andExpect(jsonPath("$.content[*].meterId", contains(replacement, s.meter)));
		}
	}

	@Test
	void purchasesMadeAtTheSameMomentKeepTheirOrderAcrossPages() throws Exception {
		for (int i = 1; i <= 3; i++) {
			s.buy(s.tenant, s.meter, "buy-" + i, 100_000).andExpect(status().isCreated());
		}
		jdbc.update("UPDATE energy_purchases SET created_at = now() WHERE meter_id = ?::uuid", s.meter);

		var ids = new HashSet<String>();
		for (int page = 0; page < 3; page++) {
			ids.add(JsonPath.read(history(s.tenant, s.meter, "?size=1&page=" + page).andReturn()
				.getResponse()
				.getContentAsString(), "$.content[0].id"));
		}
		assertThat(ids).hasSize(3);
	}

	@Test
	void strangersGet404AndBadPagesA400() throws Exception {
		PurchaseScenario other = new PurchaseScenario(mvc, ledger);

		history(other.landlord, s.meter, "").andExpect(status().isNotFound());
		history(other.tenant, s.meter, "").andExpect(status().isNotFound());
		history(s.tenant, UUID.randomUUID().toString(), "").andExpect(status().isNotFound());
		for (String bad : new String[] { "?page=-1", "?size=0", "?size=101" }) {
			history(s.tenant, s.meter, bad).andExpect(status().isBadRequest());
		}
	}

	private ResultActions history(String token, String meter, String query) throws Exception {
		return mvc.perform(authorised(get("/api/v1/meters/" + meter + "/purchases" + query), token));
	}

	/** The credit push may move the status on at any moment, if another test's context is consuming events. */
	private static Map<String, Object> withoutStatus(Map<String, Object> receipt) {
		Map<String, Object> rest = new HashMap<>(receipt);
		assertThat(rest.remove("status")).isNotNull();
		return rest;
	}

	private UUID idOf(String token) throws Exception {
		return UUID.fromString(JsonPath.read(
				mvc.perform(authorised(get("/api/v1/me"), token)).andReturn().getResponse().getContentAsString(),
				"$.id"));
	}

}
