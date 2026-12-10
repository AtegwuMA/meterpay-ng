package com.theodomart.energy.tariff.serviceImpl;

import com.theodomart.energy.common.error.TemporarilyUnavailableException;
import com.theodomart.energy.tariff.service.TariffVersionView;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Each building's price in Redis (DESIGN 17.18): the version in force and those starting while the entry lives, so a
 * scheduled price starts on time although nothing is written at that moment.
 *
 * <p>A price change does not delete the entry but replaces it with a {@link #CHANGING} marker, just before it commits.
 * While the marker stands readers use the database and cannot store anything, so one that read the old price just before
 * the commit cannot put it back just after.
 */
@Component
class TariffCache {

	private static final Logger log = LoggerFactory.getLogger(TariffCache.class);

	/** Entries are replaced when a price changes. This only bounds the life of one nobody asks for. */
	static final Duration TTL = Duration.ofMinutes(5);

	static final String CHANGING = "changing";

	/** Far longer than a commit, or than a reader takes from the database to {@link #store}. */
	static final Duration CHANGING_TTL = Duration.ofSeconds(10);

	/** A purchase holds its meter's lock while it looks here, so an outage must not cost each one a timeout. */
	static final Duration PAUSE_AFTER_FAILURE = Duration.ofSeconds(5);

	private final StringRedisTemplate redis;

	private final JsonMapper json;

	private final Clock clock;

	private volatile Instant pausedUntil = Instant.MIN;

	TariffCache(StringRedisTemplate redis, JsonMapper json, Clock clock) {
		this.redis = redis;
		this.json = json;
		this.clock = clock;
	}

	/** The version in force at that moment, or empty if only the database can say. */
	Optional<TariffVersionView> find(UUID buildingId, Instant at) {
		if (paused()) {
			return Optional.empty();
		}
		try {
			String value = redis.opsForValue().get(key(buildingId));
			if (value == null || value.equals(CHANGING)) {
				return Optional.empty();
			}
			return json.readValue(value, Entry.class)
				.versions()
				.stream()
				.filter(version -> !version.effectiveFrom().isAfter(at))
				.reduce((earlier, later) -> later);
		}
		catch (RuntimeException ex) {
			pause(ex);
			return Optional.empty();
		}
	}

	/** @param versions the one in force and those starting within {@link #TTL}, earliest first */
	void store(UUID buildingId, List<TariffVersionView> versions) {
		if (paused()) {
			return;
		}
		try {
			redis.opsForValue().setIfAbsent(key(buildingId), json.writeValueAsString(new Entry(versions)), TTL);
		}
		catch (RuntimeException ex) {
			pause(ex);
		}
	}

	/**
	 * Takes the building's price out of use as the current transaction commits. If Redis cannot be told, the transaction
	 * rolls back: otherwise tenants could be charged the old price once Redis is back.
	 *
	 * @throws TemporarilyUnavailableException from the commit, with nothing saved
	 */
	void dropOnCommit(UUID buildingId) {
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void beforeCommit(boolean readOnly) {
				markChanging(buildingId);
			}
		});
	}

	private void markChanging(UUID buildingId) {
		try {
			redis.opsForValue().set(key(buildingId), CHANGING, CHANGING_TTL);
		}
		catch (RuntimeException ex) {
			log.error("Tariff change refused, Redis did not answer: buildingId={}", buildingId, ex);
			throw new TemporarilyUnavailableException("Prices cannot be changed right now. Nothing was saved. Try again shortly.",
					ex);
		}
	}

	private boolean paused() {
		return clock.instant().isBefore(pausedUntil);
	}

	private void pause(RuntimeException ex) {
		pausedUntil = clock.instant().plus(PAUSE_AFTER_FAILURE);
		log.error("Tariff cache is off for {} s, prices come from the database", PAUSE_AFTER_FAILURE.toSeconds(), ex);
	}

	static String key(UUID buildingId) {
		return "tariff:v1:" + buildingId;
	}

	record Entry(List<TariffVersionView> versions) {
	}

}
