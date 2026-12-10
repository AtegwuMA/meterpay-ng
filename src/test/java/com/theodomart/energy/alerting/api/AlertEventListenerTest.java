package com.theodomart.energy.alerting.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.theodomart.energy.alerting.service.AlertService;
import com.theodomart.energy.alerting.service.RaiseAlertCommand;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class AlertEventListenerTest {

	private static final String OCCURRED = "2026-12-07T10:15:30.123456Z";

	private final AlertService alerts = mock();

	private final AlertEventListener listener = new AlertEventListener(alerts, JsonMapper.builder().build());

	private final UUID eventId = UUID.randomUUID();

	private final UUID meter = UUID.randomUUID();

	@ParameterizedTest
	@CsvSource({ "LowCredit, LOW_CREDIT", "MeterCutoff, CUTOFF" })
	void meterEventsRaiseTheirAlert(String eventType, String alertType) {
		listener.onEvent(record(eventType, "{\"meterId\": \"%s\", \"creditBalanceWh\": 400}".formatted(meter)));

		ArgumentCaptor<RaiseAlertCommand> raised = ArgumentCaptor.forClass(RaiseAlertCommand.class);
		verify(alerts).raise(raised.capture());
		assertThat(raised.getValue().sourceEventId()).isEqualTo(eventId);
		assertThat(raised.getValue().meterId()).isEqualTo(meter);
		assertThat(raised.getValue().type()).isEqualTo(alertType);
		assertThat(raised.getValue().raisedAt()).isEqualTo(Instant.parse(OCCURRED));
		assertThat(raised.getValue().details()).contains("\"creditBalanceWh\":400").contains(meter.toString());
	}

	@ParameterizedTest
	@CsvSource({ "REGISTER_DECREASE, TAMPER_REGISTER_DECREASE",
			"CONSUMPTION_WHILE_CUTOFF, TAMPER_CONSUMPTION_WHILE_CUTOFF" })
	void eachTamperRuleRaisesItsAlert(String rule, String alertType) {
		listener.onEvent(record("MeterTamperDetected",
				"{\"meterId\": \"%s\", \"rule\": \"%s\"}".formatted(meter, rule)));

		ArgumentCaptor<RaiseAlertCommand> raised = ArgumentCaptor.forClass(RaiseAlertCommand.class);
		verify(alerts).raise(raised.capture());
		assertThat(raised.getValue().type()).isEqualTo(alertType);
	}

	@Test
	void aSettlementWithoutItsFinalReadingRaisesAnAlert() {
		listener.onEvent(record("MeterSettled", settled("TIMEOUT")));

		ArgumentCaptor<RaiseAlertCommand> raised = ArgumentCaptor.forClass(RaiseAlertCommand.class);
		verify(alerts).raise(raised.capture());
		assertThat(raised.getValue().type()).isEqualTo("SETTLED_WITHOUT_FINAL_READING");
	}

	@Test
	void aSettlementOnItsFinalReadingRaisesNone() {
		listener.onEvent(record("MeterSettled", settled("READING")));

		verifyNoInteractions(alerts);
	}

	@Test
	void onlyAReplacementThatLeftUseUnbilledRaisesAnAlert() {
		String payload = "{\"meterId\": \"%s\", \"unbilledGap\": %s}";

		listener.onEvent(record("MeterReplaced", payload.formatted(meter, false)));
		verifyNoInteractions(alerts);

		listener.onEvent(record("MeterReplaced", payload.formatted(meter, true)));
		ArgumentCaptor<RaiseAlertCommand> raised = ArgumentCaptor.forClass(RaiseAlertCommand.class);
		verify(alerts).raise(raised.capture());
		assertThat(raised.getValue().type()).isEqualTo("METER_REPLACED_UNBILLED_GAP");
		assertThat(raised.getValue().meterId()).isEqualTo(meter);
	}

	@Test
	void otherEventsAreSkipped() {
		listener.onEvent(record("WalletToppedUp", "{}"));

		verifyNoInteractions(alerts);
	}

	@Test
	void aMalformedEventFailsAsNotRetryable() {
		String bad = """
				{"eventId": "%s", "eventType": "MeterCutoff", "occurredAt": "yesterday", "payload": {"meterId": "%s"}}"""
			.formatted(eventId, meter);

		assertThatThrownBy(() -> listener.onEvent(new ConsumerRecord<>("energy.events.v1", 0, 0, "k", bad)))
			.isInstanceOf(IllegalArgumentException.class);
		verifyNoInteractions(alerts);
	}

	private String settled(String from) {
		return "{\"meterId\": \"%s\", \"settledFrom\": \"%s\"}".formatted(meter, from);
	}

	private ConsumerRecord<String, String> record(String eventType, String payload) {
		String value = """
				{"eventId": "%s", "eventType": "%s", "occurredAt": "%s", "payload": %s}"""
			.formatted(eventId, eventType, OCCURRED, payload);
		return new ConsumerRecord<>("energy.events.v1", 0, 0, meter.toString(), value);
	}

}
