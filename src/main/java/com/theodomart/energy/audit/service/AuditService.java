package com.theodomart.energy.audit.service;

public interface AuditService {

	/**
	 * Appends the action to the audit log in the caller's transaction, so the action and its record commit or roll
	 * back together. Audited writes take turns on one database lock until their transactions end, which keeps the
	 * hash chain in order (ADR-0008).
	 *
	 * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
	 */
	void record(AuditRecord record);

	/**
	 * Walks the whole chain from its first row and reports the first row that is out of place or changed (M7-05). Reads
	 * one snapshot, so rows committing meanwhile are left for the next check.
	 */
	AuditVerificationView verify();

}
