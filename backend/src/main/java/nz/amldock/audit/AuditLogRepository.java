package nz.amldock.audit;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface AuditLogRepository
        extends JpaRepository<AuditLog, Long>, JpaSpecificationExecutor<AuditLog> {

    List<AuditLog> findAllByEntityTypeAndEntityIdOrderByCreatedAtDesc(String entityType, Long entityId);

    List<AuditLog> findAllByEntityTypeAndEntityIdInOrderByCreatedAtDesc(
            String entityType, Collection<Long> entityIds);

    /** Whether something had happened to one thing by {@code by}, even if the thing has since gone. */
    boolean existsByEntityTypeAndEntityIdAndActionAndCreatedAtLessThanEqual(
            String entityType, Long entityId, AuditAction action, Instant by);
}
