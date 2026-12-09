package com.theodomart.energy.audit.service;

public enum AuditChainProblem {

	/** The row does not point at the row before it: a row was removed, inserted or reordered. */
	WRONG_PREVIOUS_HASH,

	/** The row's contents no longer hash to its stored hash: the row was changed. */
	HASH_MISMATCH

}
