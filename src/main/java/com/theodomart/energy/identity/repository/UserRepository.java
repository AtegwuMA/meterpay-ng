package com.theodomart.energy.identity.repository;

import com.theodomart.energy.common.domain.Role;
import com.theodomart.energy.identity.domain.User;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, UUID> {

	/** Expects the normalised (lower case) form; see {@link User#normaliseEmail}. */
	Optional<User> findByEmail(String email);

	/** For changing the password. Waits for logins and refreshes under way, and holds back new ones. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select u from User u where u.id = :id")
	Optional<User> findByIdForUpdate(@Param("id") UUID id);

	/** For issuing a token. Many may hold this at once, but none while the password is being changed. */
	@Lock(LockModeType.PESSIMISTIC_READ)
	@Query("select u from User u where u.id = :id")
	Optional<User> findByIdForShare(@Param("id") UUID id);

	/**
	 * Takes the same shared lock, if the password is still the one just checked. SQL, so that Postgres tests the hash
	 * again after waiting: a user already loaded would keep showing the old one.
	 */
	@Query(value = "SELECT id FROM users WHERE id = :id AND password_hash = :passwordHash FOR SHARE",
			nativeQuery = true)
	Optional<UUID> lockIfPasswordIsStill(@Param("id") UUID id, @Param("passwordHash") String passwordHash);

	boolean existsByEmail(String email);

	boolean existsByRole(Role role);

}
