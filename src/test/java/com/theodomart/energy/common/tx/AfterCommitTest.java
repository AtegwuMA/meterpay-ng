package com.theodomart.energy.common.tx;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class AfterCommitTest {

	private final TransactionTemplate transactions = new TransactionTemplate(new NoDatabase());

	private final AtomicInteger runs = new AtomicInteger();

	@Test
	void theActionWaitsForTheCommit() {
		transactions.executeWithoutResult(status -> {
			AfterCommit.run(runs::incrementAndGet);
			assertThat(runs).hasValue(0);
		});

		assertThat(runs).hasValue(1);
	}

	@Test
	void aRollbackDropsIt() {
		transactions.executeWithoutResult(status -> {
			AfterCommit.run(runs::incrementAndGet);
			status.setRollbackOnly();
		});

		assertThat(runs).hasValue(0);
	}

	@Test
	void withoutATransactionItRunsAtOnce() {
		AfterCommit.run(runs::incrementAndGet);

		assertThat(runs).hasValue(1);
	}

	private static final class NoDatabase extends AbstractPlatformTransactionManager {

		@Override
		protected Object doGetTransaction() {
			return new Object();
		}

		@Override
		protected void doBegin(Object transaction, TransactionDefinition definition) {
		}

		@Override
		protected void doCommit(DefaultTransactionStatus status) {
		}

		@Override
		protected void doRollback(DefaultTransactionStatus status) {
		}

	}

}
