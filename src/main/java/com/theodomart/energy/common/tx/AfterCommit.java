package com.theodomart.energy.common.tx;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** For effects a rollback cannot undo, such as counting: work that was rolled back, then retried, must count once. */
public final class AfterCommit {

	private AfterCommit() {
	}

	/** Runs the action once the current transaction commits, never if it rolls back. With no transaction, runs it now. */
	public static void run(Runnable action) {
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			action.run();
			return;
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				action.run();
			}
		});
	}

}
