package com.theodomart.energy.common.web;

import jakarta.servlet.http.HttpServletRequest;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;

/**
 * The address a request is rate limited by (DESIGN 11). Behind a proxy this is only the client's if
 * {@code server.forward-headers-strategy} is set; the header itself is never read here, since anyone can send one.
 */
public final class ClientIp {

	private static final int IPV6_NETWORK_BYTES = 8;

	private ClientIp() {
	}

	public static String of(HttpServletRequest request) {
		return normalise(request.getRemoteAddr());
	}

	/** One IPv6 customer gets a whole /64, so the address within it says nothing and would be a free way round a limit. */
	static String normalise(String address) {
		// Only a literal IPv6 address has a colon. Anything else is never parsed, so no name is ever looked up.
		if (address == null || address.indexOf(':') < 0) {
			return String.valueOf(address);
		}
		try {
			InetAddress parsed = InetAddress.getByName(address);
			if (parsed instanceof Inet6Address) {
				byte[] network = parsed.getAddress();
				Arrays.fill(network, IPV6_NETWORK_BYTES, network.length, (byte) 0);
				return InetAddress.getByAddress(network).getHostAddress() + "/64";
			}
			return parsed.getHostAddress();
		}
		catch (UnknownHostException ex) {
			return address;
		}
	}

}
