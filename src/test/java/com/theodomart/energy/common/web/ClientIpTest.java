package com.theodomart.energy.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientIpTest {

	@ParameterizedTest
	@CsvSource({ "102.89.1.7, 102.89.1.7", "::ffff:102.89.1.7, 102.89.1.7",
			"2001:db8:1:2:aaaa:bbbb:cccc:dddd, 2001:db8:1:2:0:0:0:0/64", "2001:db8:1:2::1, 2001:db8:1:2:0:0:0:0/64",
			"2001:db8:1:3::1, 2001:db8:1:3:0:0:0:0/64", "not:an:address, not:an:address", "some-host, some-host" })
	void ipv6IsLimitedByItsNetwork(String address, String expected) {
		assertThat(ClientIp.normalise(address)).isEqualTo(expected);
	}

	/** Anyone can send the header. Only the container may turn it into the remote address, when told to. */
	@Test
	void aForwardedHeaderIsNotBelieved() {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setRemoteAddr("102.89.1.7");
		request.addHeader("X-Forwarded-For", "1.1.1.1");

		assertThat(ClientIp.of(request)).isEqualTo("102.89.1.7");
	}

}
