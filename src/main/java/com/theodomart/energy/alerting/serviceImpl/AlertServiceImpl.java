package com.theodomart.energy.alerting.serviceImpl;

import com.theodomart.energy.alerting.domain.Alert;
import com.theodomart.energy.alerting.domain.AlertStatus;
import com.theodomart.energy.alerting.domain.AlertType;
import com.theodomart.energy.alerting.repository.AlertRepository;
import com.theodomart.energy.alerting.service.AlertService;
import com.theodomart.energy.alerting.service.AlertView;
import com.theodomart.energy.alerting.service.RaiseAlertCommand;
import com.theodomart.energy.common.error.InvalidRequestException;
import com.theodomart.energy.common.error.ResourceNotFoundException;
import com.theodomart.energy.meter.service.MeterService;
import java.time.Clock;
import java.util.Arrays;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class AlertServiceImpl implements AlertService {

	// Newest first; the id breaks ties so a page boundary never repeats or skips an alert.
	private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("raisedAt"), Sort.Order.desc("id"));

	private static final Logger log = LoggerFactory.getLogger(AlertServiceImpl.class);

	private final AlertRepository alerts;

	private final MeterService meters;

	private final ObjectMapper json;

	private final ApplicationEventPublisher events;

	private final Clock clock;

	public AlertServiceImpl(AlertRepository alerts, MeterService meters, ObjectMapper json,
			ApplicationEventPublisher events, Clock clock) {
		this.alerts = alerts;
		this.meters = meters;
		this.json = json;
		this.events = events;
		this.clock = clock;
	}

	@Override
	@Transactional
	public boolean raise(RaiseAlertCommand command) {
		AlertType type = AlertType.valueOf(command.type());
		UUID landlordId = meters.landlordOf(command.meterId());
		UUID alertId = UUID.randomUUID();
		boolean raised = alerts.insertIfAbsent(alertId, command.meterId(), landlordId, type.name(),
				type.severity().name(), command.details(), command.sourceEventId(), command.raisedAt(),
				clock.instant()) == 1;
		if (raised) {
			// Notified after the commit (AlertNotifier), so nobody hears of an alert that rolled back.
			events.publishEvent(new AlertRaised(alertId, command.meterId(), landlordId, type, command.details()));
			log.info("Alert raised: type={} meterId={} landlordId={} eventId={}", type, command.meterId(), landlordId,
					command.sourceEventId());
		}
		else {
			log.info("Alert already raised for this event: type={} meterId={} eventId={}", type, command.meterId(),
					command.sourceEventId());
		}
		return raised;
	}

	@Override
	@Transactional(readOnly = true)
	public Page<AlertView> list(UUID landlordId, String status, int page, int size) {
		PageRequest request = PageRequest.of(page, size, NEWEST_FIRST);
		Page<Alert> found = status == null ? alerts.findByLandlordId(landlordId, request)
				: alerts.findByLandlordIdAndStatus(landlordId, parseStatus(status), request);
		return found.map(this::toView);
	}

	@Override
	@Transactional
	public AlertView acknowledge(UUID landlordId, UUID alertId) {
		Alert alert = find(landlordId, alertId);
		if (alert.acknowledge(landlordId, clock.instant())) {
			log.info("Alert acknowledged: alertId={} landlordId={}", alertId, landlordId);
		}
		return toView(alerts.save(alert));
	}

	@Override
	@Transactional
	public AlertView resolve(UUID landlordId, UUID alertId) {
		Alert alert = find(landlordId, alertId);
		if (alert.resolve(landlordId, clock.instant())) {
			log.info("Alert resolved: alertId={} landlordId={}", alertId, landlordId);
		}
		return toView(alerts.save(alert));
	}

	private Alert find(UUID landlordId, UUID alertId) {
		return alerts.findByIdAndLandlordId(alertId, landlordId)
			.orElseThrow(() -> new ResourceNotFoundException("Alert " + alertId + " was not found."));
	}

	private static AlertStatus parseStatus(String status) {
		try {
			return AlertStatus.valueOf(status);
		}
		catch (IllegalArgumentException ex) {
			throw new InvalidRequestException(
					"status must be one of " + Arrays.toString(AlertStatus.values()) + ", not " + status + ".");
		}
	}

	private AlertView toView(Alert alert) {
		return new AlertView(alert.getId(), alert.getMeterId(), alert.getType().name(), alert.getSeverity().name(),
				alert.getStatus().name(), json.readTree(alert.getDetails()), alert.getRaisedAt(),
				alert.getAcknowledgedAt(), alert.getResolvedAt());
	}

}
