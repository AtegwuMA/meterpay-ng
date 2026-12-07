package com.theodomart.energy.alerting.repository;

import com.theodomart.energy.alerting.domain.Alert;
import com.theodomart.energy.alerting.domain.AlertStatus;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** No delete: a resolved alert stays as the record of what happened to the meter. */
public interface AlertRepository extends Repository<Alert, UUID> {

	/**
	 * Raises an alert unless its event already raised one, and returns how many rows it inserted. The unique key on
	 * {@code source_event_id} decides between redeliveries, not a lookup first.
	 */
	@Modifying
	@Query(value = """
			INSERT INTO alerts (id, meter_id, landlord_id, type, severity, status, details, source_event_id, raised_at,
				created_at, version)
			VALUES (:id, :meterId, :landlordId, :type, :severity, 'OPEN', CAST(:details AS jsonb), :sourceEventId,
				:raisedAt, :createdAt, 0)
			ON CONFLICT (source_event_id) DO NOTHING
			""", nativeQuery = true)
	int insertIfAbsent(@Param("id") UUID id, @Param("meterId") UUID meterId, @Param("landlordId") UUID landlordId,
			@Param("type") String type, @Param("severity") String severity, @Param("details") String details,
			@Param("sourceEventId") UUID sourceEventId, @Param("raisedAt") Instant raisedAt,
			@Param("createdAt") Instant createdAt);

	/** Someone else's alert is not found, so the caller answers 404 for both. */
	Optional<Alert> findByIdAndLandlordId(UUID id, UUID landlordId);

	Page<Alert> findByLandlordId(UUID landlordId, Pageable pageable);

	Page<Alert> findByLandlordIdAndStatus(UUID landlordId, AlertStatus status, Pageable pageable);

	Alert save(Alert alert);

}
