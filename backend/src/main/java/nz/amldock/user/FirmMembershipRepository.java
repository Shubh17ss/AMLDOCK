package nz.amldock.user;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public interface FirmMembershipRepository extends JpaRepository<FirmMembership, Long> {

    /** What JwtAuthenticationFilter checks a token's seat against: two columns by primary key. */
    @Query("SELECT new nz.amldock.user.TokenState(m.tokenVersion, m.active) FROM FirmMembership m WHERE m.id = :id")
    Optional<TokenState> findTokenState(@Param("id") Long id);

    List<FirmMembership> findByUserIdOrderByIdAsc(Long userId);
    List<FirmMembership> findByUserIdAndActiveTrueOrderByIdAsc(Long userId);
    List<FirmMembership> findByUserIdIn(Collection<Long> userIds);
    /** Every row of one account in one entity: one firm-level seat, or one per branch (V74). */
    List<FirmMembership> findByUserIdAndRealEstateFirmIdOrderByIdAsc(Long userId, Long realEstateFirmId);

    /**
     * The one seat at {@code (firm, branch)}: the firm-level row when {@code branchId} is null, else
     * that branch's. Filtered here rather than derived, so a null branch means IS NULL plainly.
     */
    default Optional<FirmMembership> findSeat(Long userId, Long firmId, Long branchId) {
        return findByUserIdAndRealEstateFirmIdOrderByIdAsc(userId, firmId).stream()
                .filter(m -> Objects.equals(m.getFirmBranchId(), branchId))
                .findFirst();
    }

    List<FirmMembership> findByRealEstateFirmIdOrderByUserIdAsc(Long realEstateFirmId);
    List<FirmMembership> findByFirmBranchIdOrderByUserIdAsc(Long firmBranchId);
}
