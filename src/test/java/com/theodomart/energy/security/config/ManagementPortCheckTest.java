package com.theodomart.energy.security.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ManagementPortCheckTest {

	@Test
	void actuatorMayNotShareThePublicPort() {
		for (MockEnvironment shared : new MockEnvironment[] { new MockEnvironment(),
				ports("8080", "8080") }) {
			assertThatThrownBy(() -> new SecurityConfig(shared)).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("management.server.port must differ from server.port");
		}
	}

	@Test
	void aPortOfItsOwnIsFine() {
		assertThatCode(() -> new SecurityConfig(ports("8080", "8081"))).doesNotThrowAnyException();
	}

	private static MockEnvironment ports(String server, String management) {
		return new MockEnvironment().withProperty("server.port", server)
			.withProperty("management.server.port", management);
	}

}
