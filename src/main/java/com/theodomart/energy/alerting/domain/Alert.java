package com.theodomart.energy.alerting.domain;

import com.theodomart.energy.common.error.IllegalStateTransitionException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * An alert about a meter (DESIGN 6.2). Created only by {@code AlertRepository.insertIfAbsent}, so a redelivered event
 * finds its alert instead of failing on the unique key. After that only the status moves, through the two methods
 * below.
 */
@Entity
@Table(name = "alerts")
public class Alert {

	@Id
	private UUID id;

	@Column(name = "meter_id", nullable = false, updatable = false)
	private UUID meterId;

	@Column(name = "landlord_id", nullable = false, updatable = false)
	private UUID landlordId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, updatable = false)
	private AlertType type;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, updatable = false)
	private AlertSeverity severity;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private AlertStatus status;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(nullable = false, updatable = false)
	private String details;

	@Column(name = "source_event_id", nullable = false, updatable = false)
	private UUID sourceEventId;

	@Column(name = "raised_at", nullable = false, updatable = false)
	private Instant raisedAt;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "acknowledged_at")
	private Instant acknowledgedAt;

	@Column(name = "acknowledged_by")
	private UUID acknowledgedBy;

	@Column(name = "resolved_at")
	private Instant resolvedAt;

	@Column(name = "resolved_by")
	private UUID resolvedBy;

	@Version
	private Long version;

	protected Alert() {
		// for JPA
	}

	/**
	 * Someone is looking at it. Repeating it changes nothing, so a retried request gets the same answer.
	 *
	 * @return false if it was already acknowledged
	 * @throws IllegalStateTransitionException if it is resolved
	 */
	public boolean acknowledge(UUID userId, Instant now) {
		if (status == AlertStatus.ACKNOWLEDGED) {
			return false;
		}
		if (status == AlertStatus.RESOLVED) {
			throw new IllegalStateTransitionException("alert", status, AlertStatus.ACKNOWLEDGED);
		}
		status = AlertStatus.ACKNOWLEDGED;
		acknowledgedBy = Objects.requireNonNull(userId, "userId");
		acknowledgedAt = Objects.requireNonNull(now, "now");
		return true;
	}

	/**
	 * Dealt with, from OPEN or ACKNOWLEDGED. Repeating it changes nothing.
	 *
	 * @return false if it was already resolved
	 */
	public boolean resolve(UUID userId, Instant now) {
		if (status == AlertStatus.RESOLVED) {
			return false;
		}
		status = AlertStatus.RESOLVED;
		resolvedBy = Objects.requireNonNull(userId, "userId");
		resolvedAt = Objects.requireNonNull(now, "now");
		return true;
	}

	public UUID getId() {
		return id;
	}

	public UUID getMeterId() {
		return meterId;
	}

	public UUID getLandlordId() {
		return landlordId;
	}

	public AlertType getType() {
		return type;
	}

	public AlertSeverity getSeverity() {
		return severity;
	}

	public AlertStatus getStatus() {
		return status;
	}

	public String getDetails() {
		return details;
	}

	public UUID getSourceEventId() {
		return sourceEventId;
	}

	public Instant getRaisedAt() {
		return raisedAt;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getAcknowledgedAt() {
		return acknowledgedAt;
	}

	public UUID getAcknowledgedBy() {
		return acknowledgedBy;
	}

	public Instant getResolvedAt() {
		return resolvedAt;
	}

	public UUID getResolvedBy() {
		return resolvedBy;
	}

	@Override
	public boolean equals(Object o) {
		if (this == o) {
			return true;
		}
		return o instanceof Alert other && Objects.equals(id, other.getId());
	}

	@Override
	public int hashCode() {
		return Objects.hashCode(id);
	}

}
