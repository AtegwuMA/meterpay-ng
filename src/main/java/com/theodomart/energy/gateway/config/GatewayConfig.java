package com.theodomart.energy.gateway.config;

import com.theodomart.energy.gateway.service.MeterReadingTopics;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GatewayProperties.class)
class GatewayConfig {

	/**
	 * Created at startup if missing, whatever the gateway: real meters report here too. Keyed by meter id, so one
	 * meter's readings stay on one partition in order (DESIGN 8.3).
	 */
	@Bean
	NewTopic meterReadingsTopic(GatewayProperties properties) {
		return TopicBuilder.name(MeterReadingTopics.METER_READINGS)
			.partitions(properties.readingsTopicPartitions())
			.build();
	}

}
