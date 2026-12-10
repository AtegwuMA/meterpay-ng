package com.theodomart.energy.meter.repository;

import com.theodomart.energy.meter.domain.GatewayType;
import com.theodomart.energy.meter.domain.Meter;
import com.theodomart.energy.meter.domain.MeterStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MeterRepository extends JpaRepository<Meter, UUID> {

	// A unit keeps its replaced meters (M7-07), so a lookup of the meter on it must leave out DECOMMISSIONED ones.
	List<Meter> findByUnitIdInAndStatusNot(Collection<UUID> unitIds, MeterStatus status);

	Optional<Meter> findByUnitIdAndStatusNot(UUID unitId, MeterStatus status);

	/** Every meter that is or was on the unit, replaced ones included. */
	List<Meter> findByUnitId(UUID unitId);

	/** The same for several units. */
	List<Meter> findByUnitIdIn(Collection<UUID> unitIds);

	List<Meter> findByGatewayTypeAndUnitIdIsNotNullAndStatusNot(GatewayType gatewayType, MeterStatus status);

	/** Meters in service whose newest reading is older than the instant, oldest silence first (M7-02). */
	@Query("""
			SELECT m FROM Meter m
			WHERE m.status NOT IN (com.theodomart.energy.meter.domain.MeterStatus.PROVISIONED,
				com.theodomart.energy.meter.domain.MeterStatus.DECOMMISSIONED)
				AND m.lastReadingAt < :before
			ORDER BY m.lastReadingAt, m.id
			""")
	List<Meter> findInServiceSilentSince(@Param("before") Instant before);

	/** SELECT ... FOR UPDATE: held until the caller's transaction ends. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("SELECT m FROM Meter m WHERE m.id = :id")
	Optional<Meter> findByIdForUpdate(@Param("id") UUID id);

}
