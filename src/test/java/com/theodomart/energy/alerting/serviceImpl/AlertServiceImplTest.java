package com.theodomart.energy.alerting.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.theodomart.energy.alerting.domain.Alert;
import com.theodomart.energy.alerting.domain.AlertSeverity;
import com.theodomart.energy.alerting.domain.AlertStatus;
import com.theodomart.energy.alerting.domain.AlertType;
import com.theodomart.energy.alerting.repository.AlertRepository;
import com.theodomart.energy.alerting.service.AlertView;
import com.theodomart.energy.alerting.service.RaiseAlertCommand;
import com.theodomart.energy.common.error.InvalidRequestException;
import com.theodomart.energy.common.error.ResourceNotFoundException;
import com.theodomart.energy.meter.service.MeterService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

class AlertServiceImplTest {

	private static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");

	private final AlertRepository alerts = mock();

	private final MeterService meters = mock();

	private final ApplicationEventPublisher events = mock();

	private final AlertServiceImpl service = new AlertServiceImpl(alerts, meters, JsonMapper.builder().build(), events,
			Clock.fixed(NOW, ZoneOffset.UTC));

	private final UUID landlord = UUID.randomUUID();

	private final UUID meter = UUID.randomUUID();

	@Test
	void anAlertIsRaisedForTheMetersLandlordWithItsTypesSeverity() {
		UUID event = UUID.randomUUID();
		Instant raisedAt = NOW.minusSeconds(3);
		when(meters.landlordOf(meter)).thenReturn(landlord);
		when(alerts.insertIfAbsent(any(), eq(meter), eq(landlord), eq("CUTOFF"), eq("WARNING"), eq("{}"), eq(event),
				eq(raisedAt), eq(NOW)))
			.thenReturn(1);

		assertThat(service.raise(new RaiseAlertCommand(event, meter, "CUTOFF", "{}", raisedAt))).isTrue();

		ArgumentCaptor<UUID> id = ArgumentCaptor.forClass(UUID.class);
		verify(alerts).insertIfAbsent(id.capture(), any(), any(), any(), any(), any(), any(), any(), any());
		verify(events).publishEvent(new AlertRaised(id.getValue(), meter, landlord, AlertType.CUTOFF, "{}"));
	}

	@Test
	void anEventThatAlreadyRaisedItsAlertRaisesNoOther() {
		when(meters.landlordOf(meter)).thenReturn(landlord);
		when(alerts.insertIfAbsent(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(0);

		assertThat(service.raise(new RaiseAlertCommand(UUID.randomUUID(), meter, "LOW_CREDIT", "{}", NOW))).isFalse();
		verifyNoInteractions(events);
	}

	@Test
	void anUnknownTypeIsRefusedBeforeAnythingIsLookedUp() {
		assertThatThrownBy(() -> service.raise(new RaiseAlertCommand(UUID.randomUUID(), meter, "FIRE", "{}", NOW)))
			.isInstanceOf(IllegalArgumentException.class);
		verifyNoInteractions(meters, alerts);
	}

	@Test
	void theListIsNewestFirstAndFiltersByStatusWhenAsked() {
		Alert alert = alert(AlertStatus.OPEN);
		when(alerts.findByLandlordId(eq(landlord), any())).thenReturn(new PageImpl<>(List.of(alert)));
		when(alerts.findByLandlordIdAndStatus(eq(landlord), eq(AlertStatus.OPEN), any()))
			.thenReturn(new PageImpl<>(List.of(alert)));

		Page<AlertView> all = service.list(landlord, null, 1, 10);
		Page<AlertView> open = service.list(landlord, "OPEN", 0, 20);

		assertThat(all.getContent()).extracting(AlertView::id).containsExactly(alert.getId());
		assertThat(open.getContent()).extracting(AlertView::status).containsExactly("OPEN");
		ArgumentCaptor<Pageable> request = ArgumentCaptor.forClass(Pageable.class);
		verify(alerts).findByLandlordId(eq(landlord), request.capture());
		assertThat(request.getValue().getPageNumber()).isEqualTo(1);
		assertThat(request.getValue().getPageSize()).isEqualTo(10);
		assertThat(request.getValue().getSort())
			.isEqualTo(Sort.by(Sort.Order.desc("raisedAt"), Sort.Order.desc("id")));
	}

	@Test
	void anUnknownStatusIsABadRequest() {
		assertThatThrownBy(() -> service.list(landlord, "SNOOZED", 0, 20))
			.isInstanceOf(InvalidRequestException.class)
			.hasMessageContaining("SNOOZED");
		verifyNoInteractions(alerts);
	}

	@Test
	void acknowledgingReturnsTheAlertWithItsDetails() {
		Alert alert = alert(AlertStatus.OPEN);
		when(alerts.findByIdAndLandlordId(alert.getId(), landlord)).thenReturn(Optional.of(alert));
		when(alerts.save(alert)).thenReturn(alert);

		AlertView view = service.acknowledge(landlord, alert.getId());

		assertThat(view.status()).isEqualTo("ACKNOWLEDGED");
		assertThat(view.acknowledgedAt()).isEqualTo(NOW);
		assertThat(view.type()).isEqualTo("CUTOFF");
		assertThat(view.severity()).isEqualTo("WARNING");
		assertThat(view.details().path("creditBalanceWh").asLong()).isEqualTo(-50);
	}

	@Test
	void resolvingAnAlreadyResolvedAlertReturnsItAsItIs() {
		Alert alert = alert(AlertStatus.OPEN);
		alert.resolve(landlord, NOW.minusSeconds(60));
		when(alerts.findByIdAndLandlordId(alert.getId(), landlord)).thenReturn(Optional.of(alert));
		when(alerts.save(alert)).thenReturn(alert);

		AlertView view = service.resolve(landlord, alert.getId());

		assertThat(view.status()).isEqualTo("RESOLVED");
		assertThat(view.resolvedAt()).isEqualTo(NOW.minusSeconds(60));
	}

	@Test
	void someoneElsesAlertIsNotFound() {
		UUID id = UUID.randomUUID();
		when(alerts.findByIdAndLandlordId(id, landlord)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.acknowledge(landlord, id)).isInstanceOf(ResourceNotFoundException.class);
		assertThatThrownBy(() -> service.resolve(landlord, id)).isInstanceOf(ResourceNotFoundException.class);
	}

	private Alert alert(AlertStatus status) {
		Alert alert = new TestAlert();
		ReflectionTestUtils.setField(alert, "id", UUID.randomUUID());
		ReflectionTestUtils.setField(alert, "meterId", meter);
		ReflectionTestUtils.setField(alert, "landlordId", landlord);
		ReflectionTestUtils.setField(alert, "type", AlertType.CUTOFF);
		ReflectionTestUtils.setField(alert, "severity", AlertSeverity.WARNING);
		ReflectionTestUtils.setField(alert, "status", status);
		ReflectionTestUtils.setField(alert, "details", "{\"creditBalanceWh\": -50}");
		ReflectionTestUtils.setField(alert, "raisedAt", NOW.minusSeconds(120));
		return alert;
	}

	/** Alert's constructor is for JPA only; a subclass reaches it from this package. */
	private static final class TestAlert extends Alert {

	}

}
