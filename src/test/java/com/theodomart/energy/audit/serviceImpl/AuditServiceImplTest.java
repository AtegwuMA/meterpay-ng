package com.theodomart.energy.audit.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.theodomart.energy.audit.repository.AuditLogRepository;
import com.theodomart.energy.audit.service.AuditRecord;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import tools.jackson.databind.json.JsonMapper;

class AuditServiceImplTest {

	private static final Instant NOW = Instant.parse("2026-12-09T10:00:00.123456789Z");

	private static final Instant STORED = Instant.parse("2026-12-09T10:00:00.123456Z");

	private final AuditLogRepository log = mock();

	private final JsonMapper json = JsonMapper.builder().build();

	private final AuditServiceImpl service = new AuditServiceImpl(log, json, Clock.fixed(NOW, ZoneOffset.UTC));

	private final UUID actor = UUID.randomUUID();

	private final UUID meter = UUID.randomUUID();

	private final AuditRecord suspended = new AuditRecord(actor, "METER_SUSPENDED", "METER", meter,
			Map.of("to", "SUSPENDED", "from", "ACTIVE"));

	@Test
	void theFirstRowFollowsTheGenesisHash() {
		when(log.newestHash()).thenReturn(List.of());

		service.record(suspended);

		Inserted row = inserted();
		assertThat(row.prevHash()).isEqualTo(AuditHash.GENESIS);
		assertThat(row.hash()).isEqualTo(AuditHash.of(json, AuditHash.GENESIS, row.id(), actor, "METER_SUSPENDED",
				"METER", meter, json.readTree(row.payload()), STORED));
	}

	@Test
	void eachRowFollowsTheNewestAndIsStoredAsItWasHashed() {
		String newest = "a".repeat(64);
		when(log.newestHash()).thenReturn(List.of(newest));

		service.record(suspended);

		Inserted row = inserted();
		assertThat(row.prevHash()).isEqualTo(newest);
		assertThat(row.payload()).isEqualTo("{\"from\":\"ACTIVE\",\"to\":\"SUSPENDED\"}");
		assertThat(row.hash()).isEqualTo(AuditHash.of(json, newest, row.id(), actor, "METER_SUSPENDED", "METER", meter,
				json.readTree(row.payload()), STORED));
	}

	@Test
	void theChainIsLockedBeforeTheNewestHashIsRead() {
		when(log.newestHash()).thenReturn(List.of());

		service.record(suspended);

		InOrder order = inOrder(log);
		order.verify(log).lockChain();
		order.verify(log).newestHash();
		order.verify(log).insert(any(), any(), any(), any(), any(), any(), any(), any(), any());
	}

	private Inserted inserted() {
		ArgumentCaptor<UUID> id = ArgumentCaptor.forClass(UUID.class);
		ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
		ArgumentCaptor<String> prevHash = ArgumentCaptor.forClass(String.class);
		ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
		// Microseconds: the time hashed must be the time TIMESTAMPTZ gives back.
		verify(log).insert(id.capture(), eq(actor), eq("METER_SUSPENDED"), eq("METER"), eq(meter), payload.capture(),
				prevHash.capture(), hash.capture(), eq(STORED));
		return new Inserted(id.getValue(), payload.getValue(), prevHash.getValue(), hash.getValue());
	}

	private record Inserted(UUID id, String payload, String prevHash, String hash) {
	}

}
