package nz.amldock.deal.version;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface DealVersionPepCheckRepository extends JpaRepository<DealVersionPepCheck, Long> {

    Optional<DealVersionPepCheck> findByDealVersionIdAndSourceNodeId(Long dealVersionId, Long sourceNodeId);

    /** For a page of owners from several versions: every pairing of the two, so match on both. */
    List<DealVersionPepCheck> findAllByDealVersionIdInAndSourceNodeIdIn(
            Collection<Long> dealVersionIds, Collection<Long> sourceNodeIds);
}
