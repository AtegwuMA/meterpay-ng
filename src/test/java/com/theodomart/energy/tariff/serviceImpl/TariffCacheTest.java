package com.theodomart.energy.tariff.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.theodomart.energy.tariff.service.TariffVersionView;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

class TariffCacheTest {

	private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");

	private final StringRedisTemplate redis = mock();

	private final ValueOperations<String, String> values = mock();

	private final Clock clock = mock();

	private final TariffCache cache = new TariffCache(redis, JsonMapper.builder().build(), clock);

	private final UUID building = UUID.randomUUID();

	private final TariffVersionView current = version(22_500, NOW.minusSeconds(3_600));

	private final TariffVersionView next = version(25_000, NOW.plusSeconds(60));

	@BeforeEach
	void redisIsUp() {
		when(redis.opsForValue()).thenReturn(values);
		when(clock.instant()).thenReturn(NOW);
	}

	@Test
	void aScheduledPriceTakesOverAtItsStartWithNothingWritten() {
		cache.store(building, List.of(current, next));
		ArgumentCaptor<String> entry = ArgumentCaptor.forClass(String.class);
		verify(values).setIfAbsent(any(), entry.capture(), any(Duration.class));
		when(values.get(TariffCache.key(building))).thenReturn(entry.getValue());

		assertThat(cache.find(building, NOW)).contains(current);
		assertThat(cache.find(building, next.effectiveFrom().minusNanos(1_000))).contains(current);
		assertThat(cache.find(building, next.effectiveFrom())).contains(next);
		assertThat(cache.find(building, current.effectiveFrom().minusSeconds(1))).as("only the database can say")
			.isEmpty();
	}

	@Test
	void aPriceBeingChangedIsAMiss() {
		when(values.get(any())).thenReturn(TariffCache.CHANGING);

		assertThat(cache.find(building, NOW)).isEmpty();
	}

	@Test
	void anEntryItCannotReadIsAMiss() {
		when(values.get(any())).thenReturn("{\"versions\": [{\"rateKoboPerKwh\": \"cheap\"}]}");

		assertThat(cache.find(building, NOW)).isEmpty();
	}

	@Test
	void anOutageIsAMissAndRedisIsAskedOnlyOnceInAWhile() {
		when(values.get(any())).thenThrow(new RedisConnectionFailureException("down"));

		for (int i = 0; i < 20; i++) {
			assertThat(cache.find(building, NOW)).isEmpty();
			cache.store(building, List.of(current));
		}
		verify(values, times(1)).get(any());
		verify(values, never()).setIfAbsent(anyString(), anyString(), any(Duration.class));

		when(clock.instant()).thenReturn(NOW.plus(TariffCache.PAUSE_AFTER_FAILURE));
		assertThat(cache.find(building, NOW)).isEmpty();
		verify(values, times(2)).get(any());
	}

	/** The price was already read from the database, so failing to keep a copy must not fail the purchase. */
	@Test
	void aPriceThatCannotBeStoredIsNotAnErrorAndPausesTheCache() {
		when(values.setIfAbsent(any(), any(), any(Duration.class))).thenThrow(new RedisConnectionFailureException("down"));

		cache.store(building, List.of(current));
		cache.store(building, List.of(current));

		verify(values, times(1)).setIfAbsent(any(), any(), any(Duration.class));
		assertThat(cache.find(building, NOW)).isEmpty();
		verify(values, never()).get(any());
	}

	private TariffVersionView version(long rate, Instant from) {
		return new TariffVersionView(UUID.randomUUID(), building, "Standard", rate, 200, from, true, from, null);
	}

}
