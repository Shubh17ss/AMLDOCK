package nz.amldock.eiv;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface EivCheckRepository extends JpaRepository<EivCheck, Long> {

    List<EivCheck> findAllByOwnershipNodeIdOrderByIdDesc(Long nodeId);

    Optional<EivCheck> findByOwnershipNodeIdAndStatus(Long nodeId, EivCheckStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from EivCheck c where c.id = :id")
    Optional<EivCheck> findLocked(@Param("id") Long id);

    /**
     * Makes everything that settles or replaces an owner's links take turns. Always taken before
     * the check's own row, so two of them can't each wait for the other. Empty if the owner is gone.
     */
    @Query(value = "SELECT id FROM ownership_node WHERE id = :nodeId FOR UPDATE", nativeQuery = true)
    Optional<Long> lockOwner(@Param("nodeId") Long nodeId);

    /** Checks due a conversation with the EIV service. SKIP LOCKED gives concurrent workers disjoint rows. */
    @Query(value = """
            SELECT id FROM eiv_check
             WHERE remote_open AND next_poll_at <= now()
             ORDER BY next_poll_at, id
             FOR UPDATE SKIP LOCKED
             LIMIT :limit
            """, nativeQuery = true)
    List<Long> findDueIds(@Param("limit") int limit);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update EivCheck c set c.nextPollAt = :until where c.id in :ids")
    void holdUntil(@Param("ids") List<Long> ids, @Param("until") Instant until);
}
