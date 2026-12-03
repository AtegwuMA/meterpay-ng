package com.theodomart.energy.gateway.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param readingsTopicPartitions for {@code meter.readings.v1} when the app creates it
 * @param simulator how the simulated meters behave (DESIGN 17.8)
 */
@ConfigurationProperties("meterpay.gateway")
public record GatewayProperties(int readingsTopicPartitions, Simulator simulator) {

	public GatewayProperties {
		if (readingsTopicPartitions < 1) {
			throw new IllegalStateException("meterpay.gateway.readings-topic-partitions must be at least 1");
		}
		if (simulator == null) {
			throw new IllegalStateException("meterpay.gateway.simulator must be configured");
		}
	}

	/** @param enabled whether {@code SimulatedMeterGateway} runs */
	public record Simulator(boolean enabled, Readings readings) {

		public Simulator {
			if (readings == null) {
				throw new IllegalStateException("meterpay.gateway.simulator.readings must be configured");
			}
		}

	}

	/**
	 * @param enabled whether simulated meters publish readings (M6-02); needs the simulator itself on
	 * @param interval how often every simulated meter reports
	 */
	public record Readings(boolean enabled, Duration interval) {

		public Readings {
			if (interval == null || interval.isZero() || interval.isNegative()) {
				throw new IllegalStateException("meterpay.gateway.simulator.readings.interval must be positive");
			}
		}

	}

}
