package com.theodomart.energy.alerting.config;

import com.theodomart.energy.common.error.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import tools.jackson.core.JacksonException;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ReadingGapProperties.class)
public class AlertingConfig {

	// 1, 2, 4, 8, 16, then 30 s: a little over two minutes, long enough for the database to come back.
	static final int MAX_RETRIES = 8;

	static final long INITIAL_INTERVAL_MS = 1_000;

	static final long MAX_INTERVAL_MS = 30_000;

	private static final Logger log = LoggerFactory.getLogger(AlertingConfig.class);

	/**
	 * The alerting consumer's own factory, so its retry policy is not another consumer's. Boot's configurer still
	 * applies the shared settings, the correlation ID interceptor included.
	 */
	@Bean
	ConcurrentKafkaListenerContainerFactory<Object, Object> alertingContainerFactory(
			ConcurrentKafkaListenerContainerFactoryConfigurer configurer, ConsumerFactory<Object, Object> consumers) {
		ConcurrentKafkaListenerContainerFactory<Object, Object> factory = new ConcurrentKafkaListenerContainerFactory<>();
		configurer.configure(factory, consumers);
		factory.setCommonErrorHandler(alertingErrorHandler());
		return factory;
	}

	/**
	 * A database that is away is retried with backoff. What no retry can fix (a malformed event, a meter that does not
	 * exist) gives up at once. Giving up loses the alert, so it is logged as an error with the event's key.
	 */
	static DefaultErrorHandler alertingErrorHandler() {
		ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(MAX_RETRIES);
		backOff.setInitialInterval(INITIAL_INTERVAL_MS);
		backOff.setMaxInterval(MAX_INTERVAL_MS);
		DefaultErrorHandler handler = new DefaultErrorHandler(
				(record, ex) -> log.error("Alert not raised, gave up on the event: key={} offset={}", record.key(),
						record.offset(), ex),
				backOff);
		handler.addNotRetryableExceptions(JacksonException.class, IllegalArgumentException.class,
				ResourceNotFoundException.class);
		return handler;
	}

}
