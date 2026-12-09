package com.theodomart.energy.audit.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AuditHashTest {

	private static final UUID ACTOR = UUID.fromString("11111111-1111-1111-1111-111111111111");

	private static final UUID ID = UUID.fromString("22222222-2222-2222-2222-222222222222");

	private static final UUID TARGET = UUID.fromString("33333333-3333-3333-3333-333333333333");

	private static final Instant AT = Instant.parse("2026-12-09T10:00:00.123456Z");

	private final JsonMapper json = JsonMapper.builder().build();

	/**
	 * Pinned to a hash worked out outside Java, from the bytes DESIGN 6.2 describes: anyone can check the chain with
	 * any SHA-256 tool, and a change to the format fails here before it breaks the stored chain.
	 */
	@Test
	void theHashIsSha256OfThePreviousHashAndTheRowAsSortedCompactJson() {
		String hash = AuditHash.of(json, AuditHash.GENESIS, ID, ACTOR, "METER_SUSPENDED", "METER", TARGET,
				payload("{\"wh\": [1, 2], \"to\": \"SUSPENDED\", \"note\": \"say \\\"hi\\\"\", \"from\": \"ACTIVE\"}"),
				AT);

		assertThat(hash).isEqualTo("273d9665af74d08639f4ac48ca27b86e0ac8a62a659a8ec4ee2f29734df7e49b");
	}

	@Test
	void theFirstRowFollowsSixtyFourZeros() {
		assertThat(AuditHash.GENESIS).hasSize(64).matches("0+");
	}

	@Test
	void keyOrderDoesNotMatterBecauseTheDatabaseReordersKeys() {
		assertThat(hash(AuditHash.GENESIS, "{\"b\": {\"y\": 1, \"x\": 2}, \"a\": 3}"))
			.isEqualTo(hash(AuditHash.GENESIS, "{\"a\": 3, \"b\": {\"x\": 2, \"y\": 1}}"));
	}

	@Test
	void anyChangeToTheRowOrItsPredecessorChangesTheHash() {
		String original = hash(AuditHash.GENESIS, "{\"amountKobo\": 100}");

		assertThat(hash(AuditHash.GENESIS, "{\"amountKobo\": 101}")).isNotEqualTo(original);
		assertThat(hash("1".repeat(64), "{\"amountKobo\": 100}")).isNotEqualTo(original);
		assertThat(AuditHash.of(json, AuditHash.GENESIS, ID, null, "METER_SUSPENDED", "METER", TARGET,
				payload("{\"amountKobo\": 100}"), AT))
			.as("system instead of a person")
			.isNotEqualTo(original);
		assertThat(AuditHash.of(json, AuditHash.GENESIS, ID, ACTOR, "METER_SUSPENDED", "METER", TARGET,
				payload("{\"amountKobo\": 100}"), AT.plusNanos(1_000)))
			.isNotEqualTo(original);
	}

	@Test
	void canonicalJsonIsCompactSortedAndKeepsArrayOrder() {
		assertThat(AuditHash.canonical(json, payload("{\"z\": null, \"a\": [3, 1, {\"d\": true, \"c\": \"x\"}]}")))
			.isEqualTo("{\"a\":[3,1,{\"c\":\"x\",\"d\":true}],\"z\":null}");
	}

	private String hash(String prevHash, String payloadJson) {
		return AuditHash.of(json, prevHash, ID, ACTOR, "METER_SUSPENDED", "METER", TARGET, payload(payloadJson), AT);
	}

	private JsonNode payload(String text) {
		return json.readTree(text);
	}

}
