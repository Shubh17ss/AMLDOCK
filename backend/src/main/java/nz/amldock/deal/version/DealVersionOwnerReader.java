package nz.amldock.deal.version;

import nz.amldock.common.exception.NotFoundException;
import nz.amldock.document.DocumentStatus;
import nz.amldock.ownership.OwnershipNodeFields;
import nz.amldock.ownership.OwnershipSubtree;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * One owner as a deal version froze them, with everyone beneath, the people behind them and their
 * documents. What the owner picker shows, and copies, for an owner who has since been removed from
 * or renamed on the live deal.
 *
 * <p><strong>Checks no permission.</strong> A version is as readable as its deal, so callers must
 * run the deal's own read check against {@link PastOwner#dealId()} before using anything here.
 */
@Component
public class DealVersionOwnerReader {

    /**
     * @param owner     the owner itself; its {@code nodeId} is the live node it was copied from,
     *                  which may no longer exist
     * @param walk      the owner and everyone beneath it, as they stood in this version
     * @param people    the person records of this version, by the live person's id
     * @param documents every document of this version
     */
    public record PastOwner(DealVersion version, DealVersionNode owner, OwnershipSubtree.Walk walk,
                            Map<Long, DealVersionPerson> people, List<DealVersionDocument> documents) {

        public Long dealId() { return version.getDealId(); }

        /** The person behind an individual, or null when the version recorded none. */
        public DealVersionPerson personOf(OwnershipNodeFields node) {
            return node.getBeneficialOwnerId() == null ? null : people.get(node.getBeneficialOwnerId());
        }

        /**
         * What the owner's Documents tab showed: files filed against the owner, plus the ID scans of
         * the person behind it. The same two halves as {@code DocumentService.listForNode}.
         */
        public List<DealVersionDocument> documentsOf(OwnershipNodeFields node) {
            return documents.stream()
                    .filter(d -> node.getNodeId().equals(d.getOwnershipNodeId())
                            || (node.getBeneficialOwnerId() != null
                                && node.getBeneficialOwnerId().equals(d.getBeneficialOwnerId())))
                    .toList();
        }
    }

    private final DealVersionRepository versions;
    private final DealVersionNodeRepository nodes;
    private final DealVersionEdgeRepository edges;
    private final DealVersionPersonRepository people;
    private final DealVersionDocumentRepository documents;

    public DealVersionOwnerReader(DealVersionRepository versions,
                                  DealVersionNodeRepository nodes,
                                  DealVersionEdgeRepository edges,
                                  DealVersionPersonRepository people,
                                  DealVersionDocumentRepository documents) {
        this.versions = versions;
        this.nodes = nodes;
        this.edges = edges;
        this.people = people;
        this.documents = documents;
    }

    /** @param versionNodeId the version copy's own id ({@code deal_version_node.id}) */
    public PastOwner read(Long versionNodeId) {
        DealVersionNode owner = nodes.findById(versionNodeId)
                .orElseThrow(() -> new NotFoundException("Past owner " + versionNodeId + " not found"));
        DealVersion version = versions.findById(owner.getDealVersionId())
                .orElseThrow(() -> new NotFoundException("Version for past owner " + versionNodeId + " not found"));
        Long vid = version.getId();

        // A version's structure is small and read whole, so the walk asks the database nothing more.
        List<DealVersionNode> allNodes = nodes.findAllByDealVersionId(vid);
        List<DealVersionEdge> allEdges = edges.findAllByDealVersionId(vid);
        OwnershipSubtree.Walk walk = OwnershipSubtree.walk(owner,
                parents -> {
                    Set<Long> from = Set.copyOf(parents);
                    return allEdges.stream().filter(e -> from.contains(e.getParentNodeId())).toList();
                },
                ids -> {
                    Set<Long> wanted = Set.copyOf(ids);
                    return allNodes.stream().filter(n -> wanted.contains(n.getNodeId())).toList();
                });

        return new PastOwner(version, owner, walk,
                people.findAllByDealVersionId(vid).stream()
                        .filter(p -> Objects.nonNull(p.getBeneficialOwnerId()))
                        .collect(Collectors.toMap(DealVersionPerson::getBeneficialOwnerId, Function.identity(), (a, b) -> a)),
                documents.findAllByDealVersionId(vid).stream()
                        .filter(d -> d.getStatus() == DocumentStatus.ACTIVE)
                        .toList());
    }
}
