package com.theodomart.energy.security.serviceImpl;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.theodomart.energy.security.config.RateLimitProperties;
import com.theodomart.energy.security.service.RateLimit;
import io.lettuce.core.RedisConnectionException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

/** What happens without Redis (DESIGN 17.17). The counting is tested against a real one, in RedisRateLimiterIT. */
class RedisRateLimiterTest {

	private static final RateLimitProperties ONE_EACH = new RateLimitProperties(Map.of(RateLimit.GLOBAL, 1,
			RateLimit.LOGIN, 1, RateLimit.REGISTER, 1, RateLimit.REFRESH, 1, RateLimit.PASSWORD, 1, RateLimit.MONEY, 1));

	private final MutableClock clock = new MutableClock();

	@Test
	void anOutageLetsRequestsThroughAndAsksRedisOnlyOnceInAWhile() {
		RedisBuckets buckets = mock();
		when(buckets.manager()).thenThrow(new RedisConnectionException("down"));
		RedisRateLimiter limiter = new RedisRateLimiter(buckets, ONE_EACH, clock);

		for (int i = 0; i < 50; i++) {
			limiter.check(RateLimit.LOGIN, "1.2.3.4", "tolu@example.com");
		}
		verify(buckets, times(1)).manager();

		clock.advance(RedisRateLimiter.PAUSE_AFTER_FAILURE.minus(Duration.ofMillis(1)));
		limiter.check(RateLimit.GLOBAL, "1.2.3.4");
		verify(buckets, times(1)).manager();

		clock.advance(Duration.ofMillis(1));
		limiter.check(RateLimit.GLOBAL, "1.2.3.4");
		verify(buckets, times(2)).manager();
	}

	@Test
	void theAppStartsAndServesWithNoRedisAtAll() throws Exception {
		int closedPort;
		try (ServerSocket socket = new ServerSocket(0)) {
			closedPort = socket.getLocalPort();
		}
		LettuceConnectionFactory redis = new LettuceConnectionFactory("localhost", closedPort);
		redis.afterPropertiesSet();
		redis.start();
		try {
			RedisRateLimiter limiter = new RedisRateLimiter(new RedisBuckets(redis, clock), ONE_EACH, clock);

			assertThatCode(() -> {
				limiter.check(RateLimit.GLOBAL, "1.2.3.4");
				limiter.check(RateLimit.GLOBAL, "1.2.3.4");
			}).doesNotThrowAnyException();
		}
		finally {
			redis.destroy();
		}
	}

}
