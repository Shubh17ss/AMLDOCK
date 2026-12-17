package nz.amldock.pep;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

public interface PepEntityCacheRepository extends JpaRepository<PepEntityCache, String> {

    /** Same reasoning as {@link PepQueryCacheRepository#upsert}: two reviewers can open one record at once. */
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO pep_entity_cache (entity_id, canonical_id, payload, fetched_at)
            VALUES (:entityId, :canonicalId, CAST(:payload AS jsonb), :fetchedAt)
            ON CONFLICT (entity_id) DO UPDATE
               SET canonical_id = EXCLUDED.canonical_id,
                   payload = EXCLUDED.payload,
                   fetched_at = EXCLUDED.fetched_at
            """, nativeQuery = true)
    void upsert(@Param("entityId") String entityId, @Param("canonicalId") String canonicalId,
                @Param("payload") String payload, @Param("fetchedAt") Instant fetchedAt);

    @Transactional
    @Modifying
    @Query(value = "DELETE FROM pep_entity_cache WHERE fetched_at < :before", nativeQuery = true)
    int deleteFetchedBefore(@Param("before") Instant before);
}
