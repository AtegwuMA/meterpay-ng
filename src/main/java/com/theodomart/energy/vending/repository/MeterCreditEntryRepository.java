package com.theodomart.energy.vending.repository;

import com.theodomart.energy.vending.domain.MeterCreditEntry;
import com.theodomart.energy.vending.service.CreditEntryType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Insert only: no update or delete methods, and the database refuses both anyway (V16). */
public interface MeterCreditEntryRepository extends Repository<MeterCreditEntry, UUID> {

	/**
	 * Inserts the entry unless its type and reference are taken, and returns how many rows it inserted. ON CONFLICT
	 * rather than catching the violation, for the same reason as the ledger (DESIGN 6.3): this joins the caller's
	 * transaction, and in Postgres a failed insert would abort it.
	 */
	@Modifying
	@Query(value = """
			INSERT INTO meter_credit_entries (id, meter_id, type, delta_wh, balance_after_wh, reference_id, created_at)
			VALUES (:id, :meterId, :type, :deltaWh, :balanceAfterWh, :referenceId, :createdAt)
			ON CONFLICT (type, reference_id) DO NOTHING
			""", nativeQuery = true)
	int insertIfAbsent(@Param("id") UUID id, @Param("meterId") UUID meterId, @Param("type") String type,
			@Param("deltaWh") long deltaWh, @Param("balanceAfterWh") long balanceAfterWh,
			@Param("referenceId") UUID referenceId, @Param("createdAt") Instant createdAt);

	Optional<MeterCreditEntry> findById(UUID id);

	Optional<MeterCreditEntry> findByTypeAndReferenceId(CreditEntryType type, UUID referenceId);

	/** Energy used, as a positive number, one row per meter that used any. {@code to} is not included. */
	@Query("""
			SELECT new com.theodomart.energy.vending.repository.MeterEnergy(e.meterId, SUM(-e.deltaWh))
			FROM MeterCreditEntry e
			WHERE e.meterId IN :meterIds AND e.createdAt >= :from AND e.createdAt < :to
				AND e.type = com.theodomart.energy.vending.service.CreditEntryType.CONSUMPTION
			GROUP BY e.meterId
			""")
	List<MeterEnergy> sumConsumptionByMeter(@Param("meterIds") Collection<UUID> meterIds, @Param("from") Instant from,
			@Param("to") Instant to);

}
