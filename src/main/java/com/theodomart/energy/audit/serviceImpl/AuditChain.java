package com.theodomart.energy.audit.serviceImpl;

import com.theodomart.energy.audit.repository.AuditLogRow;
import com.theodomart.energy.audit.service.AuditChainProblem;
import com.theodomart.energy.audit.service.AuditVerificationView;
import java.time.Instant;
import tools.jackson.databind.ObjectMapper;

/**
 * Checks rows one at a time, oldest first, against the chain's rule (DESIGN 6.2). Stops at the first bad row: after
 * a break nothing later can be trusted, and the first one is where a person starts looking.
 */
final class AuditChain {

	private final ObjectMapper json;

	private String expectedPrevHash = AuditHash.GENESIS;

	private long rowsVerified;

	private AuditLogRow broken;

	private AuditChainProblem problem;

	AuditChain(ObjectMapper json) {
		this.json = json;
	}

	/** @return false once the chain is broken, after which further rows are ignored */
	boolean accept(AuditLogRow row) {
		if (broken != null) {
			return false;
		}
		if (!row.prevHash().equals(expectedPrevHash)) {
			return fail(row, AuditChainProblem.WRONG_PREVIOUS_HASH);
		}
		String recomputed = AuditHash.of(json, row.prevHash(), row.id(), row.actorId(), row.action(),
				row.targetType(), row.targetId(), json.readTree(row.payloadJson()), row.occurredAt());
		if (!recomputed.equals(row.hash())) {
			return fail(row, AuditChainProblem.HASH_MISMATCH);
		}
		expectedPrevHash = row.hash();
		rowsVerified++;
		return true;
	}

	AuditVerificationView result(Instant checkedAt) {
		if (broken == null) {
			return new AuditVerificationView(true, rowsVerified, expectedPrevHash, null, null, null, checkedAt);
		}
		return new AuditVerificationView(false, rowsVerified, expectedPrevHash, broken.seq(), broken.id(), problem,
				checkedAt);
	}

	private boolean fail(AuditLogRow row, AuditChainProblem why) {
		broken = row;
		problem = why;
		return false;
	}

}
