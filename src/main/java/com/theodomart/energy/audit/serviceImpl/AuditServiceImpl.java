package com.theodomart.energy.audit.serviceImpl;

import com.theodomart.energy.audit.repository.AuditLogRepository;
import com.theodomart.energy.audit.repository.AuditLogRow;
import com.theodomart.energy.audit.service.AuditRecord;
import com.theodomart.energy.audit.service.AuditService;
import com.theodomart.energy.audit.service.AuditVerificationView;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class AuditServiceImpl implements AuditService {

	private static final Logger LOG = LoggerFactory.getLogger(AuditServiceImpl.class);

	static final int PAGE_SIZE = 500;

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

	// REPEATABLE_READ: the pages are separate queries and must read one snapshot. Writers commit in seq order (they
	// hold the chain lock until commit), so a snapshot always holds a whole prefix of the chain, never a gap.
	@Override
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public AuditVerificationView verify() {
		AuditChain chain = new AuditChain(json);
		long afterSeq = Long.MIN_VALUE;
		List<AuditLogRow> page;
		do {
			page = log.pageAfter(afterSeq, PAGE_SIZE);
			for (AuditLogRow row : page) {
				if (!chain.accept(row)) {
					return report(chain);
				}
				afterSeq = row.seq();
			}
		}
		while (page.size() == PAGE_SIZE);
		return report(chain);
	}

	private AuditVerificationView report(AuditChain chain) {
		AuditVerificationView view = chain.result(clock.instant());
		if (!view.intact()) {
			LOG.error("Audit chain broken at seq {} (row {}): {} after {} sound rows", view.brokenAtSeq(),
					view.brokenRowId(), view.problem(), view.rowsVerified());
		}
		return view;
	}

}
