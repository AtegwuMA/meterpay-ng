package com.theodomart.energy.audit.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;

import com.theodomart.energy.audit.repository.AuditLogRow;
import com.theodomart.energy.audit.service.AuditChainProblem;
import com.theodomart.energy.audit.service.AuditVerificationView;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class AuditChainTest {

	private static final Instant AT = Instant.parse("2026-12-09T10:00:00.123456Z");

	private static final Instant CHECKED = Instant.parse("2026-12-09T11:00:00Z");

	private final JsonMapper json = JsonMapper.builder().build();

	@Test
	void anIntactChainVerifiesToItsNewestHash() {
		List<AuditLogRow> rows = chainOf(3);

		AuditVerificationView view = walk(rows);

		assertThat(view).isEqualTo(new AuditVerificationView(true, 3, rows.get(2).hash(), null, null, null, CHECKED));
	}

	@Test
	void anEmptyLogIsIntactAtTheGenesisHash() {
		AuditVerificationView view = walk(List.of());

		assertThat(view.intact()).isTrue();
		assertThat(view.rowsVerified()).isZero();
		assertThat(view.headHash()).isEqualTo(AuditHash.GENESIS);
	}

	@Test
	void tamperedRowBreaksVerification() {
		List<AuditLogRow> rows = chainOf(4);
		AuditLogRow honest = rows.get(1);
		// A payment quietly made smaller, hash left as it was.
		rows.set(1, new AuditLogRow(honest.seq(), honest.id(), honest.actorId(), honest.action(), honest.targetType(),
				honest.targetId(), "{\"step\": 1, \"amountKobo\": 100}", honest.prevHash(), honest.hash(),
				honest.occurredAt()));

		AuditVerificationView view = walk(rows);

		assertThat(view.intact()).isFalse();
		assertThat(view.problem()).isEqualTo(AuditChainProblem.HASH_MISMATCH);
		assertThat(view.brokenAtSeq()).isEqualTo(honest.seq());
		assertThat(view.brokenRowId()).isEqualTo(honest.id());
		assertThat(view.rowsVerified()).isOne();
		assertThat(view.headHash()).isEqualTo(rows.get(0).hash());
	}

	@Test
	void aRowRehashedAfterTamperingStillBreaksTheNextRow() {
		List<AuditLogRow> rows = chainOf(3);
		AuditLogRow honest = rows.get(1);
		String forgedPayload = "{\"step\":99}";
		rows.set(1, new AuditLogRow(honest.seq(), honest.id(), honest.actorId(), honest.action(), honest.targetType(),
				honest.targetId(), forgedPayload, honest.prevHash(),
				AuditHash.of(json, honest.prevHash(), honest.id(), honest.actorId(), honest.action(),
						honest.targetType(), honest.targetId(), json.readTree(forgedPayload), honest.occurredAt()),
				honest.occurredAt()));

		AuditVerificationView view = walk(rows);

		assertThat(view.problem()).isEqualTo(AuditChainProblem.WRONG_PREVIOUS_HASH);
		assertThat(view.brokenAtSeq()).isEqualTo(rows.get(2).seq());
		assertThat(view.rowsVerified()).isEqualTo(2);
	}

	@Test
	void aRemovedRowBreaksTheLinkOfTheRowAfterIt() {
		List<AuditLogRow> rows = chainOf(3);
		rows.remove(1);

		AuditVerificationView view = walk(rows);

		assertThat(view.problem()).isEqualTo(AuditChainProblem.WRONG_PREVIOUS_HASH);
		assertThat(view.brokenRowId()).isEqualTo(rows.get(1).id());
	}

	@Test
	void aChainThatDoesNotStartAtGenesisIsBroken() {
		List<AuditLogRow> rows = chainOf(2);
		rows.removeFirst();

		AuditVerificationView view = walk(rows);

		assertThat(view.intact()).isFalse();
		assertThat(view.rowsVerified()).isZero();
		assertThat(view.headHash()).isEqualTo(AuditHash.GENESIS);
	}

	@Test
	void rowsAfterTheFirstBreakAreNotChecked() {
		List<AuditLogRow> rows = chainOf(3);
		AuditChain chain = new AuditChain(json);
		AuditLogRow first = rows.get(0);

		assertThat(chain.accept(rows.get(1))).isFalse();
		assertThat(chain.accept(first)).isFalse();
		assertThat(chain.result(CHECKED).brokenRowId()).isEqualTo(rows.get(1).id());
	}

	private AuditVerificationView walk(List<AuditLogRow> rows) {
		AuditChain chain = new AuditChain(json);
		rows.forEach(chain::accept);
		return chain.result(CHECKED);
	}

	/** Rows as AuditServiceImpl writes them, payloads as Postgres prints JSONB (with a space after the colon). */
	private List<AuditLogRow> chainOf(int size) {
		List<AuditLogRow> rows = new ArrayList<>();
		String prev = AuditHash.GENESIS;
		for (int i = 0; i < size; i++) {
			UUID id = UUID.randomUUID();
			UUID target = UUID.randomUUID();
			UUID actor = i % 2 == 0 ? null : UUID.randomUUID();
			String payload = "{\"step\": " + i + ", \"amountKobo\": 500000}";
			Instant at = AT.plusSeconds(i);
			String hash = AuditHash.of(json, prev, id, actor, "TOP_UP_PAID", "TOP_UP", target, json.readTree(payload),
					at);
			rows.add(new AuditLogRow(10L + i, id, actor, "TOP_UP_PAID", "TOP_UP", target, payload, prev, hash, at));
			prev = hash;
		}
		return rows;
	}

}
