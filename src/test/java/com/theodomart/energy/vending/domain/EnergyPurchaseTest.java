package com.theodomart.energy.vending.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class EnergyPurchaseTest {

	private static final Instant BOUGHT = Instant.parse("2026-12-10T10:00:00Z");

	private static final Instant PUSHED = Instant.parse("2026-12-10T10:00:02.123456789Z");

	@Test
	void theFirstPushMarksThePurchaseToTheMicrosecondPostgresKeeps() {
		EnergyPurchase purchase = purchase(PurchaseStatus.CREDIT_PUSH_PENDING);

		assertThat(purchase.markCreditPushed(PUSHED)).isTrue();

		assertThat(purchase.getStatus()).isEqualTo(PurchaseStatus.CREDIT_PUSHED);
		assertThat(purchase.getUpdatedAt()).isEqualTo(Instant.parse("2026-12-10T10:00:02.123456Z"));
		assertThat(purchase.getCreatedAt()).isEqualTo(BOUGHT);
	}

	/** The push is delivered at least once, so a repeat is ordinary and must not look like a new one. */
	@Test
	void aRepeatedPushChangesNothing() {
		EnergyPurchase purchase = purchase(PurchaseStatus.CREDIT_PUSH_PENDING);
		purchase.markCreditPushed(PUSHED);

		assertThat(purchase.markCreditPushed(PUSHED.plusSeconds(60))).isFalse();

		assertThat(purchase.getUpdatedAt()).isEqualTo(Instant.parse("2026-12-10T10:00:02.123456Z"));
	}

	@Test
	void aPurchaseNotWaitingForAPushCannotBeMarked() {
		EnergyPurchase purchase = purchase(PurchaseStatus.COMPLETED);

		assertThatIllegalStateException().isThrownBy(() -> purchase.markCreditPushed(PUSHED))
			.withMessageContaining("is COMPLETED, not waiting for a credit push");

		assertThat(purchase.getStatus()).isEqualTo(PurchaseStatus.COMPLETED);
		assertThat(purchase.getUpdatedAt()).isEqualTo(BOUGHT);
	}

	/** As JPA would load it: purchases are inserted with SQL, so there is no other way to make one. */
	private static EnergyPurchase purchase(PurchaseStatus status) {
		EnergyPurchase purchase = new EnergyPurchase();
		ReflectionTestUtils.setField(purchase, "id", UUID.randomUUID());
		ReflectionTestUtils.setField(purchase, "status", status);
		ReflectionTestUtils.setField(purchase, "createdAt", BOUGHT);
		ReflectionTestUtils.setField(purchase, "updatedAt", BOUGHT);
		return purchase;
	}

}
