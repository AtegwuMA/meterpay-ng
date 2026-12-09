package com.theodomart.energy.audit.serviceImpl;

import com.theodomart.energy.audit.repository.AuditLogRepository;
import com.theodomart.energy.audit.service.AuditRecord;
import com.theodomart.energy.audit.service.AuditService;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class AuditServiceImpl implements AuditService {

	private final AuditLogRepository log;

	private final ObjectMapper json;

	private final Clock clock;

	public AuditServiceImpl(AuditLogRepository log, ObjectMapper json, Clock clock) {
		this.log = log;
		this.json = json;
		this.clock = clock;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void record(AuditRecord record) {
		JsonNode payload = json.valueToTree(record.payload());
		// Microseconds, as TIMESTAMPTZ stores them, so the time hashed is the time read back.
		Instant occurredAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
		UUID id = UUID.randomUUID();
		log.lockChain();
		List<String> newest = log.newestHash();
		String prevHash = newest.isEmpty() ? AuditHash.GENESIS : newest.getFirst();
		String hash = AuditHash.of(json, prevHash, id, record.actorId(), record.action(), record.targetType(),
				record.targetId(), payload, occurredAt);
		log.insert(id, record.actorId(), record.action(), record.targetType(), record.targetId(),
				AuditHash.canonical(json, payload), prevHash, hash, occurredAt);
	}

}
