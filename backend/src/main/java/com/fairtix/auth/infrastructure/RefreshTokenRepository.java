package com.fairtix.auth.infrastructure;

import com.fairtix.auth.domain.RefreshToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    /** A fresh read, past the persistence context: whether the token is still unrevoked. */
    boolean existsByIdAndRevokedFalse(UUID id);

    /**
     * Ends every session of the account. Flushes first, so a pending update of the user row
     * (the new password, the anonymised email) takes that row's lock before this statement
     * runs; {@code AuthController.refresh} share-locks the same row, see there.
     */
    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM RefreshToken t WHERE t.userId = :userId")
    void deleteAllByUserId(@Param("userId") UUID userId);

    @Modifying
    @Query("DELETE FROM RefreshToken t WHERE t.expiresAt < :cutoff")
    void deleteExpiredBefore(@Param("cutoff") Instant cutoff);
}
