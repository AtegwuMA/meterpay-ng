package com.theodomart.energy.vending.repository;

import com.theodomart.energy.vending.domain.EnergyPurchase;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** No delete: a purchase is a receipt. */
public interface EnergyPurchaseRepository extends Repository<EnergyPurchase, UUID> {

	/**
	 * Inserts the purchase unless its idempotency key is taken, and returns how many rows it inserted. ON CONFLICT
	 * rather than catching the violation, because this runs inside the purchase's transaction, which a failed insert
	 * would abort in Postgres (DESIGN 6.3).
	 */
	@Modifying
	@Query(value = """
			INSERT INTO energy_purchases (id, tenant_id, meter_id, amount_kobo, vat_basis_points, vat_kobo, fee_kobo,
				net_kobo, energy_wh, tariff_version_id, journal_entry_id, idempotency_key, status, created_at,
				updated_at, version)
			VALUES (:id, :tenantId, :meterId, :amountKobo, :vatBasisPoints, :vatKobo, :feeKobo, :netKobo, :energyWh,
				:tariffVersionId, :journalEntryId, :idempotencyKey, :status, :createdAt, :createdAt, 0)
			ON CONFLICT (idempotency_key) DO NOTHING
			""", nativeQuery = true)
	int insertIfAbsent(@Param("id") UUID id, @Param("tenantId") UUID tenantId, @Param("meterId") UUID meterId,
			@Param("amountKobo") long amountKobo, @Param("vatBasisPoints") int vatBasisPoints,
			@Param("vatKobo") long vatKobo, @Param("feeKobo") long feeKobo, @Param("netKobo") long netKobo,
			@Param("energyWh") long energyWh, @Param("tariffVersionId") UUID tariffVersionId,
			@Param("journalEntryId") UUID journalEntryId, @Param("idempotencyKey") String idempotencyKey,
			@Param("status") String status, @Param("createdAt") Instant createdAt);

	Optional<EnergyPurchase> findById(UUID id);

	EnergyPurchase saveAndFlush(EnergyPurchase purchase);

	Optional<EnergyPurchase> findByIdempotencyKey(String idempotencyKey);

	/** Newest first, for refunds at tenancy end (DESIGN 17.10). The id breaks a tie in time. */
	List<EnergyPurchase> findByTenantIdAndMeterIdInOrderByCreatedAtDescIdDesc(UUID tenantId,
			Collection<UUID> meterIds);

	Page<EnergyPurchase> findByMeterIdIn(Collection<UUID> meterIds, Pageable pageable);

	Page<EnergyPurchase> findByTenantIdAndMeterIdIn(UUID tenantId, Collection<UUID> meterIds, Pageable pageable);

	/** One row per meter with a purchase from {@code from} (included) to {@code to} (not included). */
	@Query("""
			SELECT new com.theodomart.energy.vending.repository.MeterSales(p.meterId, COUNT(p), SUM(p.amountKobo),
				SUM(p.vatKobo), SUM(p.feeKobo), SUM(p.netKobo), SUM(p.energyWh))
			FROM EnergyPurchase p
			WHERE p.meterId IN :meterIds AND p.createdAt >= :from AND p.createdAt < :to
			GROUP BY p.meterId
			""")
	List<MeterSales> sumByMeter(@Param("meterIds") Collection<UUID> meterIds, @Param("from") Instant from,
			@Param("to") Instant to);

}
