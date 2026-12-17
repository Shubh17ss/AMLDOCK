package nz.amldock.user;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {

    /** What JwtAuthenticationFilter checks a token against: two columns by primary key. */
    @Query("SELECT new nz.amldock.user.TokenState(u.tokenVersion, u.active) FROM User u WHERE u.id = :id")
    Optional<TokenState> findTokenState(@Param("id") Long id);

    /**
     * The user row, locked until the transaction ends. Membership changes take it first, so two
     * entities adding the same address at once cannot both see "no other active membership".
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.id = :id")
    Optional<User> findByIdForUpdate(@Param("id") Long id);

    /*
     * Addresses are compared with lower() on both sides so the V78 indexes on lower(email) are used;
     * Spring's IgnoreCase derivation compares upper() and would not.
     */

    /**
     * The one active account on this address, if any: who signs in with it. At most one exists
     * (uq_app_user_active_email_lower).
     */
    @Query("SELECT u FROM User u WHERE lower(u.email) = lower(:email) AND u.active = true")
    Optional<User> findActiveByEmail(@Param("email") String email);

    /** Every account on this address, active or not, oldest first. */
    @Query("SELECT u FROM User u WHERE lower(u.email) = lower(:email) ORDER BY u.id")
    List<User> findAllByEmail(@Param("email") String email);

    /** Whether an active account other than {@code id} holds this address. */
    @Query("SELECT COUNT(u) > 0 FROM User u WHERE lower(u.email) = lower(:email) AND u.active = true AND u.id <> :id")
    boolean existsActiveByEmailAndIdNot(@Param("email") String email, @Param("id") Long id);

    /** Whether any active account holds this address. */
    @Query("SELECT COUNT(u) > 0 FROM User u WHERE lower(u.email) = lower(:email) AND u.active = true")
    boolean existsActiveByEmail(@Param("email") String email);

    boolean existsByPublicId(String publicId);
    List<User> findByRealEstateFirmIdOrderByIdAsc(Long realEstateFirmId);
    List<User> findByFirmBranchIdOrderByIdAsc(Long firmBranchId);

    /** Everyone active in a role — the recipients of a platform-wide notice such as a new query. */
    List<User> findByRoleAndActiveTrue(Role role);
}
