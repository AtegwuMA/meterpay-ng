package com.theodomart.energy.meter.repository;

import com.theodomart.energy.meter.domain.GatewayType;
import com.theodomart.energy.meter.domain.Meter;
import com.theodomart.energy.meter.domain.MeterStatus;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MeterRepository extends JpaRepository<Meter, UUID> {

	List<Meter> findByUnitIdIn(Collection<UUID> unitIds);

	Optional<Meter> findByUnitId(UUID unitId);

	List<Meter> findByGatewayTypeAndUnitIdIsNotNullAndStatusNot(GatewayType gatewayType, MeterStatus status);

	/** SELECT ... FOR UPDATE: held until the caller's transaction ends. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("SELECT m FROM Meter m WHERE m.id = :id")
	Optional<Meter> findByIdForUpdate(@Param("id") UUID id);

}
