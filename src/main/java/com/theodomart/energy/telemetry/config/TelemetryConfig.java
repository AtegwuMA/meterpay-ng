package com.theodomart.energy.telemetry.config;

import com.theodomart.energy.common.error.ResourceNotFoundException;
import com.theodomart.energy.gateway.service.MeterReadingTopics;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.ConcurrentKafkaListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.core.JacksonException;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ ReadingPartitionProperties.class, ReadingIngestionProperties.class,
		SupplyProperties.class, SettlementProperties.class, ReplacementProperties.class })
public class TelemetryConfig {

	private static final Logger log = LoggerFactory.getLogger(TelemetryConfig.class);

	/** One partition: the DLT is read by a person, not by a scaled-out consumer. */
	@Bean
	NewTopic meterReadingsDeadLetterTopic() {
		return TopicBuilder.name(MeterReadingTopics.METER_READINGS_DLT).partitions(1).build();
	}

	/**
	 * A factory of its own, so ingestion's retry policy does not become every listener's. Boot's configurer still
	 * applies the shared settings, the correlation ID interceptor included.
	 */
	@Bean
	ConcurrentKafkaListenerContainerFactory<Object, Object> readingsContainerFactory(
			ConcurrentKafkaListenerContainerFactoryConfigurer configurer, ConsumerFactory<Object, Object> consumers,
			KafkaOperations<Object, Object> kafka, ReadingIngestionProperties properties) {
		ConcurrentKafkaListenerContainerFactory<Object, Object> factory = new ConcurrentKafkaListenerContainerFactory<>();
		configurer.configure(factory, consumers);
		factory.setCommonErrorHandler(readingsErrorHandler(kafka, properties));
		return factory;
	}

	/**
	 * DESIGN 8.3 step 7: a reading that fails is retried {@code maxRetries} times (a database that is briefly away),
	 * then published to the DLT with the exception in its headers and the partition left moving. What no retry can
	 * fix goes there at once: a malformed message, an invalid reading, a meter that does not exist, a month with no
	 * partition.
	 */
	static DefaultErrorHandler readingsErrorHandler(KafkaOperations<Object, Object> kafka,
			ReadingIngestionProperties properties) {
		DeadLetterPublishingRecoverer deadLetters = new DeadLetterPublishingRecoverer(kafka,
				// A negative partition lets the producer choose by key, whatever the DLT's partition count.
				(record, ex) -> new TopicPartition(MeterReadingTopics.METER_READINGS_DLT, -1));
		DefaultErrorHandler handler = new DefaultErrorHandler((record, ex) -> {
			log.warn("Reading sent to the DLT: key={} partition={} offset={} error={}", record.key(),
					record.partition(), record.offset(), rootCause(ex).getClass().getSimpleName());
			deadLetters.accept(record, ex);
		}, new FixedBackOff(properties.retryInterval().toMillis(), properties.maxRetries()));
		handler.addNotRetryableExceptions(JacksonException.class, IllegalArgumentException.class,
				DataIntegrityViolationException.class);
		return handler;
	}

	/** The supply consumer's own factory, for the same reason as ingestion's. */
	@Bean
	ConcurrentKafkaListenerContainerFactory<Object, Object> supplyContainerFactory(
			ConcurrentKafkaListenerContainerFactoryConfigurer configurer, ConsumerFactory<Object, Object> consumers,
			SupplyProperties properties) {
		ConcurrentKafkaListenerContainerFactory<Object, Object> factory = new ConcurrentKafkaListenerContainerFactory<>();
		configurer.configure(factory, consumers);
		factory.setCommonErrorHandler(supplyErrorHandler(properties));
		return factory;
	}

	/**
	 * A device that is down or busy is retried with backoff. What no retry can fix (a malformed event, a meter that
	 * does not exist, a meter the gateway cannot drive) gives up at once. Giving up is logged as an error: the meter
	 * is CUTOFF in the cloud and its credit keeps falling, so the debt is still billed, but the power is still on.
	 */
	static DefaultErrorHandler supplyErrorHandler(SupplyProperties properties) {
		ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(properties.maxRetries());
		backOff.setInitialInterval(properties.initialInterval().toMillis());
		backOff.setMultiplier(properties.multiplier());
		backOff.setMaxInterval(properties.maxInterval().toMillis());
		DefaultErrorHandler handler = new DefaultErrorHandler(
				(record, ex) -> log.error("Cutoff gave up, relay may still be closed: key={} offset={} error={}",
						record.key(), record.offset(), rootCause(ex).getClass().getSimpleName(), ex),
				backOff);
		handler.addNotRetryableExceptions(JacksonException.class, IllegalArgumentException.class,
				ResourceNotFoundException.class);
		return handler;
	}

	private static Throwable rootCause(Throwable ex) {
		Throwable cause = ex;
		while (cause.getCause() != null && cause.getCause() != cause) {
			cause = cause.getCause();
		}
		return cause;
	}

}
