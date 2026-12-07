package com.theodomart.energy.property.event;

import com.theodomart.energy.outbox.service.DomainEvent;
import java.time.Instant;
import java.util.UUID;

/**
 * A landlord ended a tenancy (DESIGN 17.10). Written in the transaction that ended it. The settlement consumer
 * (M6-08) opens the unit's meter relay and refunds the tenant's unused credit once the final reading is in.
 *
 * @param endedAt the instant the tenancy ended; a reading taken after it is the meter's final reading
 */
public record TenancyEnded(UUID tenancyId, UUID unitId, UUID tenantId, UUID landlordId, Instant endedAt)
		implements DomainEvent {

	public static final String TYPE = "TenancyEnded";

	@Override
	public String aggregateType() {
		return "TENANCY";
	}

	@Override
	public UUID aggregateId() {
		return tenancyId;
	}

	@Override
	public String eventType() {
		return TYPE;
	}

}
