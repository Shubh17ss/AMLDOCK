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

    /** How many runs an owner has had, leaving out the given statuses. */
    long countByOwnershipNodeIdAndStatusNotIn(Long nodeId, java.util.Collection<PepCheckStatus> excluded);

    /**
     * Each owner's latest run that answered something (PASSED, FAILED or OVERRIDDEN), for a page of
     * the PEPs register. Owners with no such run are absent from the result.
     */
    @Query(value = """
            SELECT DISTINCT ON (ownership_node_id) * FROM pep_check
             WHERE ownership_node_id IN (:nodeIds)
               AND status IN ('PASSED', 'FAILED', 'OVERRIDDEN')
             ORDER BY ownership_node_id, id DESC
            """, nativeQuery = true)
    List<PepCheck> findLatestAnsweredByNodeIds(@Param("nodeIds") java.util.Collection<Long> nodeIds);

    /**
     * The run a verified version keeps for each owner: the latest that answered something, or the
     * latest of any other kind if none has. Owners never screened are absent from the result.
     */
    @Query(value = """
            SELECT DISTINCT ON (ownership_node_id) * FROM pep_check
             WHERE ownership_node_id IN (:nodeIds)
               AND status <> 'SUPERSEDED'
             ORDER BY ownership_node_id, (status IN ('PASSED', 'FAILED', 'OVERRIDDEN')) DESC, id DESC
            """, nativeQuery = true)
    List<PepCheck> findLatestForVersion(@Param("nodeIds") java.util.Collection<Long> nodeIds);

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
