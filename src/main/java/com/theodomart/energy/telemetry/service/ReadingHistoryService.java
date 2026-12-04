package com.theodomart.energy.telemetry.service;

import com.theodomart.energy.security.service.CurrentUser;
import java.time.Instant;
import java.util.UUID;

public interface ReadingHistoryService {

	/**
	 * The meter's readings in {@code [from, to)}, oldest first (DESIGN 9, M6-06). {@code to} defaults to now and
	 * {@code from} to a day before {@code to}. Only the meter's landlord and its current tenant may read it.
	 *
	 * @throws com.theodomart.energy.common.error.ResourceNotFoundException for anyone else, or no such meter
	 * @throws com.theodomart.energy.common.error.InvalidRequestException if {@code from} is not before {@code to}, or
	 * the range is longer than 31 days
	 */
	ReadingHistoryView history(CurrentUser user, UUID meterId, Instant from, Instant to);

}
