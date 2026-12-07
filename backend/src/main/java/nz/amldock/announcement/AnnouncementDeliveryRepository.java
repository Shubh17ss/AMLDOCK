package nz.amldock.announcement;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

/**
 * The announcement email outbox. Claimed exactly as {@code DealNotificationRepository} claims:
 * two SKIP LOCKED queries, each matching its own partial index, so concurrent workers in any
 * number of instances take disjoint rows.
 */
public interface AnnouncementDeliveryRepository extends JpaRepository<AnnouncementDelivery, Long> {

    @Query(value = """
            SELECT id FROM announcement_delivery
             WHERE status = 'IN_PROGRESS' AND claimed_at < :staleBefore
             ORDER BY claimed_at, id
             FOR UPDATE SKIP LOCKED
             LIMIT :limit
            """, nativeQuery = true)
    List<Long> findStaleClaimIds(@Param("staleBefore") Instant staleBefore, @Param("limit") int limit);

    @Query(value = """
            SELECT id FROM announcement_delivery
             WHERE status = 'PENDING' AND next_attempt_at <= now()
             ORDER BY next_attempt_at, id
             FOR UPDATE SKIP LOCKED
             LIMIT :limit
            """, nativeQuery = true)
    List<Long> findDueIds(@Param("limit") int limit);

    /** One PENDING row for every active user with an address: the whole audience in one statement. */
    @Modifying
    @Query(value = """
            INSERT INTO announcement_delivery (announcement_id, recipient_user_id, recipient_email, recipient_name)
            SELECT :announcementId, u.id, u.email, u.full_name
              FROM app_user u
             WHERE u.is_active = true AND u.email IS NOT NULL AND btrim(u.email) <> ''
            """, nativeQuery = true)
    int enqueueForActiveUsers(@Param("announcementId") Long announcementId);

    @Query(value = """
            SELECT count(*) FROM app_user u
             WHERE u.is_active = true AND u.email IS NOT NULL AND btrim(u.email) <> ''
            """, nativeQuery = true)
    long countActiveAudience();

    /** Delivery counts per announcement and status, for the console's history. */
    @Query(value = """
            SELECT announcement_id AS announcementId, status AS status, count(*) AS total
              FROM announcement_delivery
             GROUP BY announcement_id, status
            """, nativeQuery = true)
    List<StatusCount> countByAnnouncementAndStatus();

    interface StatusCount {
        Long getAnnouncementId();
        String getStatus();
        Long getTotal();
    }
}
