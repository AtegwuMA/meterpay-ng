package com.theodomart.energy.tariff.repository;

import com.theodomart.energy.tariff.domain.TariffVersion;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** A plain Repository, not JpaRepository, so versions have no delete methods to call (DESIGN 5.2 rule 4). */
public interface TariffVersionRepository extends Repository<TariffVersion, UUID> {

	TariffVersion saveAndFlush(TariffVersion version);

	Optional<TariffVersion> findById(UUID id);

	Page<TariffVersion> findByPlanId(UUID planId, Pageable pageable);

	/** The version in force at that moment: the latest one that has started and was not withdrawn. */
	Optional<TariffVersion> findFirstByPlanIdAndWithdrawnAtIsNullAndEffectiveFromLessThanEqualOrderByEffectiveFromDesc(
			UUID planId, Instant at);

	/** Standing versions that start after {@code after}, up to and including {@code until}, earliest first. */
	@Query("""
			SELECT v FROM TariffVersion v
			WHERE v.planId = :planId AND v.withdrawnAt IS NULL AND v.effectiveFrom > :after AND v.effectiveFrom <= :until
			ORDER BY v.effectiveFrom
			""")
	List<TariffVersion> findStarting(@Param("planId") UUID planId, @Param("after") Instant after,
			@Param("until") Instant until);

	/**
	 * Withdraws the version if it has not started and is not withdrawn already. The condition is the whole rule, in one
	 * statement, so no read beforehand can be outdated by the time it runs (DESIGN 6.2).
	 *
	 * @return 1 if withdrawn, 0 if it had started or was withdrawn already
	 */
	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query(value = """
			UPDATE tariff_versions SET withdrawn_at = :now
			WHERE id = :id AND effective_from > :now AND withdrawn_at IS NULL
			""", nativeQuery = true)
	int withdraw(@Param("id") UUID id, @Param("now") Instant now);

}
