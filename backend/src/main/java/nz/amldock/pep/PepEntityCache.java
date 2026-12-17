package nz.amldock.pep;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/** The full OpenSanctions record behind a match, fetched when a reviewer opens it. */
@Entity
@Table(name = "pep_entity_cache")
public class PepEntityCache {

    @Id
    @Column(name = "entity_id", length = 255)
    private String entityId;

    @Column(name = "canonical_id", nullable = false, length = 255)
    private String canonicalId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private String payload;

    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    public String getEntityId() { return entityId; }
    public String getCanonicalId() { return canonicalId; }
    public String getPayload() { return payload; }
    public Instant getFetchedAt() { return fetchedAt; }
}
