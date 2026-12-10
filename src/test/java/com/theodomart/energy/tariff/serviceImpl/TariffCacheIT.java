package com.theodomart.energy.tariff.serviceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.theodomart.energy.IntegrationTest;
import com.theodomart.energy.common.error.TemporarilyUnavailableException;
import com.theodomart.energy.tariff.service.NewTariffVersion;
import com.theodomart.energy.tariff.service.TariffService;
import com.theodomart.energy.tariff.service.TariffVersionView;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** The cached price against a real Redis and real commits (DESIGN 17.18, M8-02). */
class TariffCacheIT extends IntegrationTest {

	@MockitoSpyBean
	private StringRedisTemplate redis;

	private final TariffService tariffs;

	private final TariffCache cache;

	private final JdbcTemplate jdbc;

	private final UUID landlord = UUID.randomUUID();

	private final UUID building = UUID.randomUUID();

	@Autowired
	TariffCacheIT(TariffService tariffs, TariffCache cache, JdbcTemplate jdbc) {
		this.tariffs = tariffs;
		this.cache = cache;
		this.jdbc = jdbc;
	}

	@BeforeEach
	void aBuilding() {
		jdbc.update("""
				INSERT INTO users (id, email, phone, password_hash, full_name, role, status, created_at, updated_at,
					version)
				VALUES (?, ?, ?, 'x', 'Cache Landlord', 'LANDLORD', 'ACTIVE', now(), now(), 0)
				""", landlord, landlord + "@example.com",
				"+234805" + ThreadLocalRandom.current().nextInt(1_000_000, 10_000_000));
		jdbc.update("""
				INSERT INTO buildings (id, landlord_id, name, address, state, lga, created_at, updated_at, version)
				VALUES (?, ?, 'Cache Court', '1 Test Road', 'Lagos', 'Ikeja', now(), now(), 0)
				""", building, landlord);
	}

	@Test
	void thePriceIsReadFromTheDatabaseOnce() {
		add(22_500, null);
		redis.delete(TariffCache.key(building));
		TariffVersionView loaded = active();

		// Behind the service's back, which nothing in the app can do, to see where the next answer comes from.
		jdbc.update("UPDATE tariff_versions SET rate_kobo_per_kwh = 1 WHERE id = ?", loaded.id());

		assertThat(active()).isEqualTo(loaded);
		assertThat(redis.getExpire(TariffCache.key(building))).isBetween(1L, TariffCache.TTL.toSeconds());
	}

	@Test
	void aNewPriceAppliesAtOnceAndAReaderOfTheOldOneCannotPutItBack() {
		add(22_500, null);
		redis.delete(TariffCache.key(building));
		TariffVersionView old = active();

		add(25_000, null);

		assertThat(active().rateKoboPerKwh()).isEqualTo(25_000);
		cache.store(building, List.of(old));
		assertThat(active().rateKoboPerKwh()).isEqualTo(25_000);
	}

	@Test
	void aScheduledPriceStartsOnTimeFromTheCache() {
		add(22_500, null);
		Instant start = Instant.now().plusSeconds(3);
		add(25_000, start);
		redis.delete(TariffCache.key(building));
		assertThat(active().rateKoboPerKwh()).isEqualTo(22_500);
		assertThat(redis.opsForValue().get(TariffCache.key(building))).contains("25000");

		await().atMost(Duration.ofSeconds(10)).until(() -> Instant.now().isAfter(start));

		assertThat(cache.find(building, Instant.now())).map(TariffVersionView::rateKoboPerKwh).contains(25_000L);
	}

	@Test
	void aWithdrawnPriceNeverStarts() {
		add(22_500, null);
		Instant start = Instant.now().plusSeconds(3);
		TariffVersionView scheduled = add(25_000, start);
		redis.delete(TariffCache.key(building));
		active();

		tariffs.withdrawVersion(landlord, building, scheduled.id());

		await().atMost(Duration.ofSeconds(10)).until(() -> Instant.now().isAfter(start));
		assertThat(active().rateKoboPerKwh()).isEqualTo(22_500);
	}

	@Test
	void aRefusedChangeLeavesThePriceAlone() {
		Instant start = Instant.now().plusSeconds(3_600);
		add(22_500, null);
		add(25_000, start);

		assertThatThrownBy(() -> add(30_000, start)).hasMessageContaining("already starts");

		assertThat(active().rateKoboPerKwh()).isEqualTo(22_500);
	}

	/** Decided by the developer: no price change without Redis, but purchases still find their price. */
	@Test
	void withoutRedisPricesAreReadButNotChanged() {
		TariffVersionView scheduled = add(22_500, Instant.now().plusSeconds(3_600));
		add(20_000, null);
		doThrow(new RedisConnectionFailureException("down")).when(redis).opsForValue();
		try {
			assertThat(active().rateKoboPerKwh()).isEqualTo(20_000);
			assertThatThrownBy(() -> add(25_000, null)).isInstanceOfSatisfying(TemporarilyUnavailableException.class,
					ex -> assertThat(ex.errorCode().status().value()).isEqualTo(503));
			assertThatThrownBy(() -> tariffs.withdrawVersion(landlord, building, scheduled.id()))
				.isInstanceOf(TemporarilyUnavailableException.class);
		}
		finally {
			reset(redis);
		}

		assertThat(tariffs.listVersions(landlord, building, 0, 10).getContent())
			.extracting(TariffVersionView::rateKoboPerKwh, TariffVersionView::withdrawnAt)
			.containsExactly(tuple(22_500L, null),
					tuple(20_000L, null));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE actor_id = ?", Long.class, landlord))
			.as("the two changes that were saved")
			.isEqualTo(2);
		// Back in use by itself. The other tests share this cache, and would prove nothing while it is off.
		redis.delete(TariffCache.key(building));
		await().atMost(Duration.ofSeconds(15)).until(() -> {
			active();
			return redis.hasKey(TariffCache.key(building));
		});
	}

	private TariffVersionView add(long rate, Instant from) {
		return tariffs.addVersion(landlord, building, new NewTariffVersion(rate, from, null));
	}

	private TariffVersionView active() {
		return tariffs.findActivePricing(building).orElseThrow().version();
	}

}
