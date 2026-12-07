package nz.amldock.issue;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PlatformIssueRepository extends JpaRepository<PlatformIssue, Long> {
    List<PlatformIssue> findAllByOrderByCreatedAtDesc();
}
