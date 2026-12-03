package com.theodomart.energy.vending.config;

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
@EnableConfigurationProperties(CreditPushProperties.class)
class VendingConfig {

	private static final Logger log = LoggerFactory.getLogger(VendingConfig.class);

	/**
	 * A factory of its own, so the credit push's retry policy does not become every listener's. Boot's configurer
	 * still applies the shared settings, the correlation ID interceptor included.
	 */
	@Bean
	ConcurrentKafkaListenerContainerFactory<Object, Object> creditPushContainerFactory(
			ConcurrentKafkaListenerContainerFactoryConfigurer configurer, ConsumerFactory<Object, Object> consumers,
			CreditPushProperties properties) {
		ConcurrentKafkaListenerContainerFactory<Object, Object> factory = new ConcurrentKafkaListenerContainerFactory<>();
		configurer.configure(factory, consumers);
		factory.setCommonErrorHandler(creditPushErrorHandler(properties));
		return factory;
	}

	/**
	 * A device that is down or busy is retried with backoff. What no retry can fix (a malformed event, a purchase or
	 * meter that does not exist, a meter the gateway cannot drive) gives up at once. Giving up leaves the purchase
	 * CREDIT_PUSH_PENDING with an error in the log: the cloud balance already has the credit, so the tenant is not
	 * cut off for it, only the meter's own register is behind.
	 */
	static DefaultErrorHandler creditPushErrorHandler(CreditPushProperties properties) {
		ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(properties.maxRetries());
		backOff.setInitialInterval(properties.initialInterval().toMillis());
		backOff.setMultiplier(properties.multiplier());
		backOff.setMaxInterval(properties.maxInterval().toMillis());
		DefaultErrorHandler handler = new DefaultErrorHandler(
				(record, ex) -> log.error("Credit push gave up, purchase left pending: purchaseId={} offset={} error={}",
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
