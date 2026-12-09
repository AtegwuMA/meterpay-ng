package com.theodomart.energy.audit.service;

import java.time.Instant;
import java.util.UUID;

/**
 * The result of walking the audit chain from its first row (M7-05).
 *
 * @param intact true when every row points at the row before it and hashes to its stored hash
 * @param rowsVerified rows proved sound, in chain order, before the first break (all rows when intact)
 * @param headHash the newest sound row's hash, or the genesis hash for an empty log. Kept somewhere else, it shows a
 * later check whether rows were cut off the end, which the chain alone cannot
 * @param brokenAtSeq the first bad row's position, or null when intact
 * @param brokenRowId the first bad row's id, or null when intact
 * @param problem what is wrong with that row, or null when intact
 */
public record AuditVerificationView(boolean intact, long rowsVerified, String headHash, Long brokenAtSeq,
		UUID brokenRowId, AuditChainProblem problem, Instant checkedAt) {

}
