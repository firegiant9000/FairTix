package com.fairtix.users.infrastructure;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.fairtix.users.domain.User;

import jakarta.persistence.LockModeType;

@Repository
public interface UserRepository extends JpaRepository<User, UUID> {
  Optional<User> findByEmail(String email);

  /** Registration's duplicate check; V57's unique index on upper(email) backs it. */
  boolean existsByEmailIgnoreCase(String email);

  /**
   * Every account whose email matches ignoring case, oldest first. At most one since V57;
   * {@code UserEmailLookup} still ranks several, as a defence.
   */
  List<User> findAllByEmailIgnoreCaseOrderByCreatedAtAscIdAsc(String email);

  /**
   * FOR SHARE on the user row: waits for a password reset or deletion that has updated the
   * row, and holds one off until the caller commits. Used by the token refresh.
   */
  @Lock(LockModeType.PESSIMISTIC_READ)
  @Query("SELECT u FROM User u WHERE u.id = :id")
  Optional<User> findAndShareLockById(@Param("id") UUID id);

  /**
   * Row-locks the user for the rest of the transaction: waits for a deletion that has
   * updated the row and then reads it as committed. Used by the password reset, which
   * rewrites the whole row ({@code User} has no {@code @Version}). Lock order: the reset
   * token row first, then this one; a deletion takes them in the same order.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT u FROM User u WHERE u.id = :id")
  Optional<User> findAndLockById(@Param("id") UUID id);

  /**
   * The stored password hash of a live (not deleted) account, read FOR SHARE: waits for a
   * password reset or deletion that has updated the row, and holds one off until the caller
   * commits. Native and scalar so it reads the row, not an entity already in the persistence
   * context (open-in-view). Used by login before it issues a refresh token.
   */
  @Query(value = "SELECT password FROM users WHERE id = :id AND deleted_at IS NULL FOR SHARE",
      nativeQuery = true)
  Optional<String> findLivePasswordHashForShare(@Param("id") UUID id);

  @Query("SELECT u.role, COUNT(u) FROM User u GROUP BY u.role")
  List<Object[]> countByRoleGrouped();
}
