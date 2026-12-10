package com.theodomart.energy.security.serviceImpl;

import io.github.bucket4j.TimeMeter;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.redis.lettuce.Bucket4jLettuce;
import io.lettuce.core.RedisClient;
import io.lettuce.core.codec.ByteArrayCodec;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.stereotype.Component;

/**
 * Bucket4j's buckets in Redis. Connects on first use, not at startup, so the app also starts while Redis is down;
 * after that Lettuce reconnects by itself. The connection closes with Spring's client.
 */
@Component
class RedisBuckets {

	/** How long a request may wait for its count. */
	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(1);

	/** A full bucket says nothing, so it is dropped this long after it has refilled. */
	private static final Duration KEPT_AFTER_REFILL = Duration.ofSeconds(10);

	private final LettuceConnectionFactory redis;

	private final Clock clock;

	private volatile ProxyManager<byte[]> manager;

	RedisBuckets(LettuceConnectionFactory redis, Clock clock) {
		this.redis = redis;
		this.clock = clock;
	}

	ProxyManager<byte[]> manager() {
		ProxyManager<byte[]> current = manager;
		return current != null ? current : connect();
	}

	private synchronized ProxyManager<byte[]> connect() {
		if (manager == null) {
			RedisClient client = (RedisClient) redis.getRequiredNativeClient();
			manager = Bucket4jLettuce.casBasedBuilder(client.connect(ByteArrayCodec.INSTANCE))
				.expirationAfterWrite(ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(KEPT_AFTER_REFILL))
				.requestTimeout(REQUEST_TIMEOUT)
				.clientClock(new WallClock(clock))
				.build();
		}
		return manager;
	}

	/** Wall clock time, because several instances of the app may share one bucket. */
	private record WallClock(Clock clock) implements TimeMeter {

		@Override
		public long currentTimeNanos() {
			return TimeUnit.MILLISECONDS.toNanos(clock.millis());
		}

		@Override
		public boolean isWallClockBased() {
			return true;
		}

	}

}
