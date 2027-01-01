package nz.amldock.document.uploadlink;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface DealUploadLinkRepository extends JpaRepository<DealUploadLink, Long> {

    Optional<DealUploadLink> findFirstByDealIdOrderByIdDesc(Long dealId);

    Optional<DealUploadLink> findByTokenHash(String tokenHash);

    /** The counters only ever change under this lock, so parallel uploads cannot pass the limit. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select l from DealUploadLink l where l.tokenHash = :hash")
    Optional<DealUploadLink> findLockedByTokenHash(@Param("hash") String hash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select l from DealUploadLink l where l.id = :id")
    Optional<DealUploadLink> findLocked(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select l from DealUploadLink l where l.dealId = :dealId and l.endedAt is null")
    Optional<DealUploadLink> findLockedCurrent(@Param("dealId") Long dealId);

    /**
     * Makes everyone creating a link on a deal take turns. Taken before the link's own row.
     * NO KEY, so it does not hold up a customer's upload, whose document row refers to the deal.
     */
    @Query(value = "SELECT id FROM deal WHERE id = :dealId FOR NO KEY UPDATE", nativeQuery = true)
    Optional<Long> lockDeal(@Param("dealId") Long dealId);

    long countByCreatedByUserIdAndCreatedAtAfter(Long userId, Instant after);
}
