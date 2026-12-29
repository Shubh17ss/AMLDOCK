package nz.amldock.issue;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface PlatformIssueRepository extends JpaRepository<PlatformIssue, Long> {
    List<PlatformIssue> findAllByOrderByCreatedAtDesc();

    /** How many this person has sent since then, for SupportRequestLimit. */
    long countByRaisedByUserIdAndCreatedAtAfter(Long userId, Instant after);
}
