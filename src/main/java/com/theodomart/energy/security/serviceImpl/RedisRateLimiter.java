package com.theodomart.energy.security.serviceImpl;

import com.theodomart.energy.common.error.RateLimitExceededException;
import com.theodomart.energy.security.config.RateLimitProperties;
import com.theodomart.energy.security.service.RateLimit;
import com.theodomart.energy.security.service.RateLimiter;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * One token bucket per limit and subject: it holds a minute's worth of requests and refills evenly, so a full burst is
 * allowed and the next request after it comes back 1/n of a minute later.
 */
@Service
class RedisRateLimiter implements RateLimiter {

	private static final Logger log = LoggerFactory.getLogger(RedisRateLimiter.class);

	/**
	 * After a failure Redis is left alone this long. Otherwise every request of an outage would wait for its own timeout,
	 * and the API would be slow instead of merely unlimited.
	 */
	static final Duration PAUSE_AFTER_FAILURE = Duration.ofSeconds(5);

	private final RedisBuckets buckets;

	private final RateLimitProperties limits;

	private final Clock clock;

	private volatile Instant pausedUntil = Instant.MIN;

	RedisRateLimiter(RedisBuckets buckets, RateLimitProperties limits, Clock clock) {
		this.buckets = buckets;
		this.limits = limits;
		this.clock = clock;
	}

	@Override
	public void check(RateLimit limit, String... subject) {
		if (clock.instant().isBefore(pausedUntil)) {
			return;
		}
		ConsumptionProbe probe;
		try {
			probe = consume(limit, subject);
		}
		catch (RuntimeException ex) {
			pausedUntil = clock.instant().plus(PAUSE_AFTER_FAILURE);
			log.error("Rate limiting is off for {} s: Redis did not answer", PAUSE_AFTER_FAILURE.toSeconds(), ex);
			return;
		}
		if (!probe.isConsumed()) {
			throw new RateLimitExceededException(secondsRoundedUp(probe.getNanosToWaitForRefill()));
		}
	}

	private ConsumptionProbe consume(RateLimit limit, String... subject) {
		int perMinute = limits.perMinute(limit);
		return buckets.manager()
			.builder()
			.build(key(limit, perMinute, subject), () -> configuration(perMinute))
			.tryConsumeAndReturnRemaining(1);
	}

	private static BucketConfiguration configuration(int perMinute) {
		return BucketConfiguration.builder()
			.addLimit(limit -> limit.capacity(perMinute).refillGreedy(perMinute, Duration.ofMinutes(1)))
			.build();
	}

	/**
	 * The subject is hashed: a key has a fixed length whatever a client sent, and Redis never holds an email address. The
	 * number is part of the key because a bucket keeps the limit it was created with.
	 */
	private static byte[] key(RateLimit limit, int perMinute, String... subject) {
		try {
			byte[] hash = MessageDigest.getInstance("SHA-256")
				.digest(String.join("\n", subject).getBytes(StandardCharsets.UTF_8));
			return ("rate-limit:" + limit.name().toLowerCase(Locale.ROOT) + ":" + perMinute + ":"
					+ HexFormat.of().formatHex(hash))
				.getBytes(StandardCharsets.UTF_8);
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("Every JVM has SHA-256", ex);
		}
	}

	private static long secondsRoundedUp(long nanos) {
		return Math.max(1, TimeUnit.NANOSECONDS.toSeconds(nanos + TimeUnit.SECONDS.toNanos(1) - 1));
	}

}
