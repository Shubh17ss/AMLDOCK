package nz.amldock.announcement;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface AnnouncementRepository extends JpaRepository<Announcement, Long> {

    List<Announcement> findAllByOrderByCreatedAtDesc();

    /** Banners still showing that this user has not closed, newest first. */
    @Query(value = """
            SELECT a.* FROM announcement a
             WHERE a.banner_ended_at IS NULL
               AND (a.banner_until IS NULL OR a.banner_until > :now)
               AND NOT EXISTS (SELECT 1 FROM announcement_dismissal d
                                WHERE d.announcement_id = a.id AND d.user_id = :userId)
             ORDER BY a.created_at DESC
            """, nativeQuery = true)
    List<Announcement> findLiveFor(@Param("userId") Long userId, @Param("now") Instant now);
}
