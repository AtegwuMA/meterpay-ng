package com.theodomart.energy.security.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.theodomart.energy.common.error.RateLimitExceededException;
import com.theodomart.energy.security.config.RateLimitProperties;
import com.theodomart.energy.security.service.RateLimit;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;

/** The counting, against a Redis of its own, so the outage here is nobody else's. */
class RedisRateLimiterIT {

	private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

	private static final String IP = "102.89.1.7";

	private final MutableClock clock = new MutableClock();

	private LettuceConnectionFactory connections;

	private StringRedisTemplate redis;

	private RedisRateLimiter limiter;

	@BeforeAll
	static void startRedis() {
		REDIS.start();
	}

	@AfterAll
	static void stopRedis() {
		REDIS.stop();
	}

	@BeforeEach
	void connect() {
		connections = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
		connections.afterPropertiesSet();
		connections.start();
		redis = new StringRedisTemplate(connections);
		redis.execute((RedisCallback<Void>) connection -> {
			connection.serverCommands().flushAll();
			return null;
		});
		limiter = limiter(5);
	}

	@AfterEach
	void disconnect() {
		connections.destroy();
	}

	@Test
	void aBurstUpToTheLimitPassesThenOneRequestComesBackAtATime() {
		useUp(5, IP, "tolu@example.com");
		assertThat(refusal(IP, "tolu@example.com").retryAfterSeconds()).isEqualTo(12);

		clock.advance(Duration.ofSeconds(11));
		assertThat(refusal(IP, "tolu@example.com").retryAfterSeconds()).isEqualTo(1);

		clock.advance(Duration.ofSeconds(1));
		useUp(1, IP, "tolu@example.com");
		assertThat(refusal(IP, "tolu@example.com").retryAfterSeconds()).isEqualTo(12);

		clock.advance(Duration.ofMinutes(5));
		useUp(5, IP, "tolu@example.com");
		assertThat(refusal(IP, "tolu@example.com")).isNotNull();
	}

	@Test
	void everySubjectAndEveryLimitHasItsOwnBucket() {
		useUp(5, IP, "tolu@example.com");

		useUp(5, IP, "ada@example.com");
		useUp(5, "102.89.1.8", "tolu@example.com");
		assertThatCode(() -> limiter.check(RateLimit.REGISTER, IP, "tolu@example.com")).doesNotThrowAnyException();
		assertThat(refusal(IP, "tolu@example.com")).isNotNull();
	}

	@Test
	void anotherInstanceOfTheAppSharesTheCount() {
		useUp(3, IP);
		RedisRateLimiter elsewhere = limiter(5);
		elsewhere.check(RateLimit.LOGIN, IP);
		elsewhere.check(RateLimit.LOGIN, IP);

		assertThat(refusal(IP)).isNotNull();
	}

	@Test
	void aChangedLimitAppliesAtOnce() {
		useUp(5, IP);

		limiter = limiter(2);

		useUp(2, IP);
		assertThat(refusal(IP)).isNotNull();
	}

	@Test
	void concurrentRequestsCannotExceedTheLimit() throws Exception {
		// The first call connects. Doing it here keeps that out of the race.
		limiter.check(RateLimit.LOGIN, "warm-up");
		ExecutorService pool = Executors.newFixedThreadPool(10);
		try {
			Callable<Boolean> request = () -> {
				try {
					limiter.check(RateLimit.LOGIN, IP);
					return true;
				}
				catch (RateLimitExceededException ex) {
					return false;
				}
			};
			List<Future<Boolean>> results = pool.invokeAll(IntStream.range(0, 30).mapToObj(i -> request).toList());

			int passed = 0;
			for (Future<Boolean> result : results) {
				passed += result.get() ? 1 : 0;
			}
			assertThat(passed).isEqualTo(5);
		}
		finally {
			pool.shutdown();
		}
	}

	@Test
	void keysHoldNoEmailAndExpire() {
		limiter.check(RateLimit.LOGIN, IP, "tolu@example.com");

		Set<String> keys = redis.keys("*");
		assertThat(keys).singleElement().asString().matches("rate-limit:login:5:[0-9a-f]{64}");
		assertThat(redis.getExpire(keys.iterator().next())).isBetween(1L, 70L);
	}

	/** Frozen, not stopped: the connection stays open and nothing answers, the slowest way for Redis to fail. */
	@Test
	void aFrozenRedisLetsRequestsThroughQuicklyAndLimitsAgainOnceItIsBack() {
		useUp(5, IP);
		assertThat(refusal(IP)).isNotNull();
		var docker = DockerClientFactory.instance().client();
		docker.pauseContainerCmd(REDIS.getContainerId()).exec();
		try {
			long start = System.nanoTime();
			useUp(100, IP);
			assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
		}
		finally {
			docker.unpauseContainerCmd(REDIS.getContainerId()).exec();
		}

		clock.advance(RedisRateLimiter.PAUSE_AFTER_FAILURE);
		// At most one request came back in those 5 seconds, and at most one was counted late by the thawed Redis.
		assertThat(IntStream.range(0, 3).filter(i -> passes()).count()).isLessThan(3);
	}

	private boolean passes() {
		try {
			limiter.check(RateLimit.LOGIN, IP);
			return true;
		}
		catch (RateLimitExceededException ex) {
			return false;
		}
	}

	private void useUp(int requests, String... subject) {
		for (int i = 0; i < requests; i++) {
			limiter.check(RateLimit.LOGIN, subject);
		}
	}

	private RateLimitExceededException refusal(String... subject) {
		return catchThrowableOfType(RateLimitExceededException.class, () -> limiter.check(RateLimit.LOGIN, subject));
	}

	private RedisRateLimiter limiter(int login) {
		return new RedisRateLimiter(new RedisBuckets(connections, clock), new RateLimitProperties(Map.of(
				RateLimit.GLOBAL, 5, RateLimit.LOGIN, login, RateLimit.REGISTER, 5, RateLimit.REFRESH, 5, RateLimit.PASSWORD, 5, RateLimit.MONEY,
				5)), clock);
	}

}
