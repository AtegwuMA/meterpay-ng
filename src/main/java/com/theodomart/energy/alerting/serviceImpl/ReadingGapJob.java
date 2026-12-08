package com.theodomart.energy.alerting.serviceImpl;

import com.theodomart.energy.alerting.config.ReadingGapProperties;
import com.theodomart.energy.alerting.service.AlertService;
import com.theodomart.energy.alerting.service.RaiseAlertCommand;
import com.theodomart.energy.meter.service.MeterService;
import com.theodomart.energy.meter.service.SilentMeterView;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * The reading gap rule (M7-02): a meter in service with no reading for 6 hours raises READING_GAP. Only an alert,
 * never TAMPER_SUSPECTED: power and network outages are common, and are not tampering.
 * <p>
 * The alert's key is made from the meter and its newest reading's time, so one silence raises one alert however
 * often the job sees it, and a meter that reports again and then goes quiet again raises a new one.
 */
@Component
public class ReadingGapJob {

	private static final Logger log = LoggerFactory.getLogger(ReadingGapJob.class);

	private final MeterService meters;

	private final AlertService alerts;

	private final ReadingGapProperties properties;

	private final ObjectMapper json;

	private final Clock clock;

	public ReadingGapJob(MeterService meters, AlertService alerts, ReadingGapProperties properties, ObjectMapper json,
			Clock clock) {
		this.meters = meters;
		this.alerts = alerts;
		this.properties = properties;
		this.json = json;
		this.clock = clock;
	}

	/** @return how many new alerts it raised */
	@Scheduled(initialDelayString = "${meterpay.alerting.reading-gap.check-interval}",
			fixedDelayString = "${meterpay.alerting.reading-gap.check-interval}")
	public int raiseForSilentMeters() {
		Instant now = clock.instant();
		int raised = 0;
		for (SilentMeterView silent : meters.silentSince(now.minus(properties.threshold()))) {
			try {
				if (alerts.raise(new RaiseAlertCommand(keyOf(silent), silent.meterId(), "READING_GAP",
						details(silent), now))) {
					raised++;
				}
			}
			catch (RuntimeException ex) {
				// The next run tries again; one meter must not hold up the others.
				log.error("Reading gap alert failed, will retry: meterId={}", silent.meterId(), ex);
			}
		}
		return raised;
	}

	static UUID keyOf(SilentMeterView silent) {
		return UUID.nameUUIDFromBytes(
				("reading-gap:" + silent.meterId() + ":" + silent.lastReadingAt()).getBytes(StandardCharsets.UTF_8));
	}

	private String details(SilentMeterView silent) {
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("meterId", silent.meterId());
		details.put("unitId", silent.unitId());
		details.put("lastReadingAt", silent.lastReadingAt());
		details.put("thresholdSeconds", properties.threshold().toSeconds());
		return json.writeValueAsString(details);
	}

}
