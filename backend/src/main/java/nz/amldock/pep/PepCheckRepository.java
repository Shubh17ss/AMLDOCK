package nz.amldock.pep;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface PepCheckRepository extends JpaRepository<PepCheck, Long> {

    /** One owner's runs, newest first, without the ones that were superseded before they started. */
    List<PepCheck> findAllByOwnershipNodeIdAndStatusNotOrderByIdDesc(Long nodeId, PepCheckStatus excluded);

    /** The owner's latest run that answered, or is about to answer, something. */
    Optional<PepCheck> findFirstByOwnershipNodeIdAndStatusNotOrderByIdDesc(Long nodeId, PepCheckStatus excluded);

    List<PepCheck> findAllByOwnershipNodeIdAndStatus(Long nodeId, PepCheckStatus status);

    /*
     * Claiming, in two queries for the same reason DocumentRepository gives: each matches its own
     * partial index (V79), and FOR UPDATE does not allow a UNION. SKIP LOCKED gives concurrent
     * workers, here or on another instance, disjoint rows.
     */

    /** Runs a worker claimed and never finished. Served by {@code idx_pep_check_stale}. */
    @Query(value = """
            SELECT id FROM pep_check
             WHERE status = 'IN_PROGRESS' AND claimed_at < :staleBefore
             ORDER BY claimed_at, id
             FOR UPDATE SKIP LOCKED
             LIMIT :limit
            """, nativeQuery = true)
    List<Long> findStaleClaimIds(@Param("staleBefore") Instant staleBefore, @Param("limit") int limit);

    /** Waiting runs whose due time has come, oldest first. Served by {@code idx_pep_check_due}. */
    @Query(value = """
            SELECT id FROM pep_check
             WHERE status = 'PENDING' AND next_attempt_at <= now()
             ORDER BY next_attempt_at, id
             FOR UPDATE SKIP LOCKED
             LIMIT :limit
            """, nativeQuery = true)
    List<Long> findDueIds(@Param("limit") int limit);
}
