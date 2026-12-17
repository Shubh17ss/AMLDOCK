package nz.amldock.pep;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/** One /match answer, reused for {@code amldock.pep.cache-ttl}. Written by an upsert; see the repository. */
@Entity
@Table(name = "pep_query_cache")
public class PepQueryCache {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "query_key", nullable = false, length = 64)
    private String queryKey;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private String response;

    @Column(name = "match_count", nullable = false)
    private int matchCount;

    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    public Long getId() { return id; }
    public String getQueryKey() { return queryKey; }
    public String getResponse() { return response; }
    public int getMatchCount() { return matchCount; }
    public Instant getFetchedAt() { return fetchedAt; }
}
