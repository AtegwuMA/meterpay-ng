package com.theodomart.energy.vending.service;

public interface MeterCreditService {

	/**
	 * Records a change to a meter's credit and applies it to the meter's balance, in the caller's transaction, so a
	 * purchase or a reading and its credit change commit together (DESIGN 8.2, 8.3).
	 * <p>
	 * Idempotent: the same type and reference again returns the entry already recorded and changes nothing,
	 * provided the meter and delta match. It checks nothing about the meter's status: whether a suspended meter
	 * may be credited is the caller's rule (M5-03).
	 *
	 * @throws com.theodomart.energy.common.error.IdempotencyConflictException if the reference was used for a
	 * different change
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException if there is no such meter
	 * @throws org.springframework.dao.OptimisticLockingFailureException if the meter changed concurrently; the
	 * caller's transaction is spoiled and the caller retries its whole unit of work
	 * @throws org.springframework.transaction.IllegalTransactionStateException if no transaction is active
	 */
	CreditEntryView apply(CreditChangeCommand command);

}
