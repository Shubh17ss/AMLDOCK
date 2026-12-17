package nz.amldock.pep;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

public interface PepQueryCacheRepository extends JpaRepository<PepQueryCache, Long> {

    Optional<PepQueryCache> findByQueryKey(String queryKey);

    /**
     * Stores an answer, replacing an older one for the same question. An upsert rather than
     * find-then-save, because two workers screening the same person at once would otherwise both
     * miss, both insert, and one would fail on the unique key.
     */
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO pep_query_cache (query_key, response, match_count, fetched_at)
            VALUES (:key, CAST(:response AS jsonb), :matchCount, :fetchedAt)
            ON CONFLICT (query_key) DO UPDATE
               SET response = EXCLUDED.response,
                   match_count = EXCLUDED.match_count,
                   fetched_at = EXCLUDED.fetched_at
            """, nativeQuery = true)
    void upsert(@Param("key") String key, @Param("response") String response,
                @Param("matchCount") int matchCount, @Param("fetchedAt") Instant fetchedAt);

    @Transactional
    @Modifying
    @Query(value = "DELETE FROM pep_query_cache WHERE fetched_at < :before", nativeQuery = true)
    int deleteFetchedBefore(@Param("before") Instant before);
}
