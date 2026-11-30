package com.theodomart.energy.vending.domain;

import com.theodomart.energy.vending.service.CreditEntryType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.Immutable;

/**
 * One change to a meter's credit. Read only through JPA: rows are inserted with ON CONFLICT by
 * {@code MeterCreditEntryRepository}, and the database refuses updates and deletes (V16).
 */
@Entity
@Immutable
@Table(name = "meter_credit_entries")
public class MeterCreditEntry {

	@Id
	private UUID id;

	@Column(name = "meter_id", nullable = false)
	private UUID meterId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private CreditEntryType type;

	@Column(name = "delta_wh", nullable = false)
	private long deltaWh;

	@Column(name = "balance_after_wh", nullable = false)
	private long balanceAfterWh;

	@Column(name = "reference_id", nullable = false)
	private UUID referenceId;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	protected MeterCreditEntry() {
		// for JPA
	}

	public UUID getId() {
		return id;
	}

	public UUID getMeterId() {
		return meterId;
	}

	public CreditEntryType getType() {
		return type;
	}

	public long getDeltaWh() {
		return deltaWh;
	}

	public long getBalanceAfterWh() {
		return balanceAfterWh;
	}

	public UUID getReferenceId() {
		return referenceId;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	@Override
	public boolean equals(Object o) {
		if (this == o) {
			return true;
		}
		return o instanceof MeterCreditEntry other && Objects.equals(id, other.getId());
	}

	@Override
	public int hashCode() {
		return Objects.hashCode(id);
	}

}
