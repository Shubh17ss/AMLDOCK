package nz.amldock.deal.version;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DealVersionNodeRepository extends JpaRepository<DealVersionNode, Long> {

    List<DealVersionNode> findAllByDealVersionId(Long dealVersionId);

    /** Every copy of one person or entity, across all deals' versions — the verification trail. */
    List<DealVersionNode> findAllByIdentityKey(UUID identityKey);

    /** One owner in one version, by the live node's id. */
    Optional<DealVersionNode> findByDealVersionIdAndSourceNodeId(Long dealVersionId, Long sourceNodeId);
}
