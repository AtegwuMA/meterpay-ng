package com.theodomart.energy.alerting.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theodomart.energy.common.error.IllegalStateTransitionException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class AlertTest {

	private static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");

	private final UUID landlord = UUID.randomUUID();

	@Test
	void anOpenAlertIsAcknowledgedThenResolved() {
		Alert alert = alert(AlertStatus.OPEN);

		assertThat(alert.acknowledge(landlord, NOW)).isTrue();
		assertThat(alert.getStatus()).isEqualTo(AlertStatus.ACKNOWLEDGED);
		assertThat(alert.getAcknowledgedBy()).isEqualTo(landlord);
		assertThat(alert.getAcknowledgedAt()).isEqualTo(NOW);

		assertThat(alert.resolve(landlord, NOW.plusSeconds(60))).isTrue();
		assertThat(alert.getStatus()).isEqualTo(AlertStatus.RESOLVED);
		assertThat(alert.getResolvedBy()).isEqualTo(landlord);
		assertThat(alert.getResolvedAt()).isEqualTo(NOW.plusSeconds(60));
	}

	@Test
	void anOpenAlertCanBeResolvedWithoutAcknowledging() {
		Alert alert = alert(AlertStatus.OPEN);

		assertThat(alert.resolve(landlord, NOW)).isTrue();
		assertThat(alert.getStatus()).isEqualTo(AlertStatus.RESOLVED);
		assertThat(alert.getAcknowledgedAt()).isNull();
	}

	@Test
	void repeatingAMoveChangesNothing() {
		Alert alert = alert(AlertStatus.OPEN);
		alert.acknowledge(landlord, NOW);

		assertThat(alert.acknowledge(UUID.randomUUID(), NOW.plusSeconds(5))).isFalse();
		assertThat(alert.getAcknowledgedBy()).isEqualTo(landlord);
		assertThat(alert.getAcknowledgedAt()).isEqualTo(NOW);

		alert.resolve(landlord, NOW.plusSeconds(10));
		assertThat(alert.resolve(UUID.randomUUID(), NOW.plusSeconds(20))).isFalse();
		assertThat(alert.getResolvedAt()).isEqualTo(NOW.plusSeconds(10));
	}

	@Test
	void aResolvedAlertCannotBeAcknowledged() {
		Alert alert = alert(AlertStatus.RESOLVED);

		assertThatThrownBy(() -> alert.acknowledge(landlord, NOW)).isInstanceOf(IllegalStateTransitionException.class);
		assertThat(alert.getStatus()).isEqualTo(AlertStatus.RESOLVED);
	}

	@Test
	void eachTypeCarriesItsSeverity() {
		assertThat(AlertType.LOW_CREDIT.severity()).isEqualTo(AlertSeverity.INFO);
		assertThat(AlertType.CUTOFF.severity()).isEqualTo(AlertSeverity.WARNING);
		assertThat(AlertType.SETTLED_WITHOUT_FINAL_READING.severity()).isEqualTo(AlertSeverity.WARNING);
		assertThat(AlertType.TAMPER_REGISTER_DECREASE.severity()).isEqualTo(AlertSeverity.CRITICAL);
		assertThat(AlertType.TAMPER_CONSUMPTION_WHILE_CUTOFF.severity()).isEqualTo(AlertSeverity.CRITICAL);
		assertThat(AlertType.READING_GAP.severity()).isEqualTo(AlertSeverity.WARNING);
	}

	@Test
	void equalityIsById() {
		Alert alert = alert(AlertStatus.OPEN);
		Alert same = alert(AlertStatus.RESOLVED);
		ReflectionTestUtils.setField(same, "id", alert.getId());

		assertThat(alert).isEqualTo(same).hasSameHashCodeAs(same).isNotEqualTo(alert(AlertStatus.OPEN));
	}

	/** Alerts are created by SQL (AlertRepository.insertIfAbsent), so a test builds one as JPA would load it. */
	private static Alert alert(AlertStatus status) {
		Alert alert = new Alert();
		ReflectionTestUtils.setField(alert, "id", UUID.randomUUID());
		ReflectionTestUtils.setField(alert, "status", status);
		return alert;
	}

}
