package nz.amldock.query;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface EntityQueryRepository extends JpaRepository<EntityQuery, Long> {
    List<EntityQuery> findAllByOrderByCreatedAtDesc();

    /** How many this person has sent since then, for SupportRequestLimit. */
    long countByRaisedByUserIdAndCreatedAtAfter(Long userId, Instant after);
}
