package nz.amldock.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long> {
    Optional<RefreshToken> findByTokenHash(String tokenHash);

    @Modifying
    @Query("UPDATE RefreshToken r SET r.revokedAt = :now WHERE r.userId = :userId AND r.revokedAt IS NULL")
    int revokeAllForUser(@Param("userId") Long userId, @Param("now") Instant now);

    /** Only the sessions in one seat; the account's sessions elsewhere carry on. */
    @Modifying
    @Query("UPDATE RefreshToken r SET r.revokedAt = :now WHERE r.membershipId = :membershipId AND r.revokedAt IS NULL")
    int revokeAllForMembership(@Param("membershipId") Long membershipId, @Param("now") Instant now);
}
