package com.theodomart.energy.alerting.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.theodomart.energy.alerting.domain.AlertType;
import com.theodomart.energy.alerting.service.Notification;
import com.theodomart.energy.alerting.service.NotificationSender;
import com.theodomart.energy.property.service.TenancyService;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class AlertNotifierTest {

	private final NotificationSender sender = mock();

	private final TenancyService tenancies = mock();

	private final AlertNotifier notifier = new AlertNotifier(sender, tenancies, JsonMapper.builder().build());

	private final UUID alert = UUID.randomUUID();

	private final UUID meter = UUID.randomUUID();

	private final UUID landlord = UUID.randomUUID();

	private final UUID unit = UUID.randomUUID();

	private final UUID tenant = UUID.randomUUID();

	@Test
	void aCutoffReachesTheLandlordAndTheUnitsTenant() {
		when(tenancies.activeTenantOf(unit)).thenReturn(Optional.of(tenant));

		notifier.onAlertRaised(raised(AlertType.CUTOFF, "{\"unitId\": \"%s\", \"creditBalanceWh\": -50}".formatted(unit)));

		List<Notification> sent = sent(2);
		assertThat(sent).extracting(Notification::recipientId, Notification::audience, Notification::topic)
			.containsExactly(tuple(landlord, "LANDLORD", "CUTOFF"),
					tuple(tenant, "TENANT", "CUTOFF"));
		assertThat(sent).allSatisfy(n -> assertThat(n.alertId()).isEqualTo(alert));
		assertThat(sent.get(0).message()).contains(meter.toString()).contains("cut off");
		assertThat(sent.get(1).subject()).isEqualTo("Your electricity is off");
	}

	@Test
	void lowCreditReachesOnlyTheTenantWithWhatIsLeft() {
		when(tenancies.activeTenantOf(unit)).thenReturn(Optional.of(tenant));

		notifier.onAlertRaised(raised(AlertType.LOW_CREDIT,
				"{\"unitId\": \"%s\", \"creditBalanceWh\": 4250}".formatted(unit)));

		Notification only = sent(1).getFirst();
		assertThat(only.recipientId()).isEqualTo(tenant);
		assertThat(only.message()).contains("4.2 kWh");
	}

	@Test
	void aVacantUnitsCutoffReachesOnlyTheLandlord() {
		when(tenancies.activeTenantOf(unit)).thenReturn(Optional.empty());

		notifier.onAlertRaised(raised(AlertType.CUTOFF, "{\"unitId\": \"%s\"}".formatted(unit)));

		assertThat(sent(1).getFirst().audience()).isEqualTo("LANDLORD");
	}

	@ParameterizedTest
	@EnumSource(names = { "SETTLED_WITHOUT_FINAL_READING", "TAMPER_REGISTER_DECREASE",
			"TAMPER_CONSUMPTION_WHILE_CUTOFF", "READING_GAP", "METER_REPLACED_UNBILLED_GAP" })
	void theOtherAlertsReachOnlyTheLandlord(AlertType type) {
		notifier.onAlertRaised(raised(type, """
				{"unitId": "%s", "previousRegisterWh": 52000, "registerWh": 51200,
				"lastReadingAt": "2026-12-08T03:00:00Z"}""".formatted(unit)));

		Notification only = sent(1).getFirst();
		assertThat(only.recipientId()).isEqualTo(landlord);
		assertThat(only.subject()).isEqualTo(AlertNotifier.landlordSubject(type));
		assertThat(only.message()).startsWith("Meter " + meter);
		verifyNoInteractions(tenancies);
	}

	@Test
	void theTamperMessageSaysWhereTheRegisterWent() {
		notifier.onAlertRaised(raised(AlertType.TAMPER_REGISTER_DECREASE,
				"{\"previousRegisterWh\": 52000, \"registerWh\": 51200}"));

		assertThat(sent(1).getFirst().message()).contains("from 52.0 to 51.2 kWh");
	}

	@Test
	void aMeterOnNoUnitHasNoTenantToTell() {
		notifier.onAlertRaised(raised(AlertType.CUTOFF, "{\"unitId\": null}"));

		assertThat(sent(1).getFirst().audience()).isEqualTo("LANDLORD");
		verifyNoInteractions(tenancies);
	}

	@Test
	void oneFailedMessageDoesNotStopTheNext() {
		when(tenancies.activeTenantOf(unit)).thenReturn(Optional.of(tenant));
		doThrow(new IllegalStateException("SMS gateway down")).doNothing().when(sender).send(any());

		notifier.onAlertRaised(raised(AlertType.CUTOFF, "{\"unitId\": \"%s\"}".formatted(unit)));

		verify(sender, times(2)).send(any());
	}

	@ParameterizedTest
	@CsvSource({ "0, 0.0", "999, 0.9", "4250, 4.2", "12000, 12.0", "-50, -0.0", "-1500, -1.5" })
	void energyIsShownInKilowattHoursWithOneDecimalRoundedDown(long wh, String expected) {
		assertThat(AlertNotifier.kwh(wh)).isEqualTo(expected);
	}

	private AlertRaised raised(AlertType type, String details) {
		return new AlertRaised(alert, meter, landlord, type, details);
	}

	private List<Notification> sent(int count) {
		ArgumentCaptor<Notification> sent = ArgumentCaptor.forClass(Notification.class);
		verify(sender, times(count)).send(sent.capture());
		return sent.getAllValues();
	}

}
