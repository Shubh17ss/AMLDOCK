package nz.amldock.ownership;

import nz.amldock.common.exception.NotFoundException;
import nz.amldock.deal.Deal;
import nz.amldock.deal.DealLifecycleService;
import nz.amldock.deal.DealRepository;
import nz.amldock.deal.DealService;
import nz.amldock.deal.version.DealVersion;
import nz.amldock.deal.version.DealVersionNode;
import nz.amldock.deal.version.DealVersionNodeRepository;
import nz.amldock.deal.version.DealVersionRepository;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.ownership.dto.VerificationTrailEntryDto;
import nz.amldock.property.PropertyRepository;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BinaryOperator;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The verifications granted to one person or entity on every deal they have been picked onto.
 *
 * <p>"The same person" is the node's identity key: a copy made from the owner picker carries its
 * source's, a node entered by hand starts its own. While they are on a deal, its current record
 * speaks for it, and an unverified one means no row. Once they are gone from it, the newest verified
 * version that has them does. Confined to the deal's firm — a person record never crosses reporting
 * entities — and within it to the deals the viewer may open: a row names the property, the branch
 * and who verified, which is the deal's own information.
 *
 * <p>Its own service rather than more of {@link OwnershipService}, which needs nothing it reads.
 */
@Service
public class VerificationTrailService {

    private static final EnumSet<NodeVerificationStatus> VERIFIED = EnumSet.of(
            NodeVerificationStatus.VERIFIED, NodeVerificationStatus.VERIFIED_WITH_EXCEPTION);

    private final OwnershipNodeRepository nodes;
    private final OwnershipStructureRepository structures;
    private final DealVersionNodeRepository versionNodes;
    private final DealVersionRepository versions;
    private final DealRepository deals;
    private final FirmBranchRepository branches;
    private final PropertyRepository properties;
    private final UserRepository users;
    private final DealLifecycleService lifecycle;

    public VerificationTrailService(OwnershipNodeRepository nodes,
                                    OwnershipStructureRepository structures,
                                    DealVersionNodeRepository versionNodes,
                                    DealVersionRepository versions,
                                    DealRepository deals,
                                    FirmBranchRepository branches,
                                    PropertyRepository properties,
                                    UserRepository users,
                                    DealLifecycleService lifecycle) {
        this.nodes = nodes;
        this.structures = structures;
        this.versionNodes = versionNodes;
        this.versions = versions;
        this.deals = deals;
        this.branches = branches;
        this.properties = properties;
        this.users = users;
        this.lifecycle = lifecycle;
    }

    @Transactional(readOnly = true)
    public List<VerificationTrailEntryDto> trail(Long dealId, Long nodeId) {
        UserPrincipal actor = currentPrincipal();
        Deal deal = deals.findById(dealId)
                .orElseThrow(() -> new NotFoundException("Deal " + dealId + " not found"));
        Long firmId = firmOf(deal);
        lifecycle.assertCanRead(deal, actor, firmId);

        OwnershipNode node = nodes.findById(nodeId)
                .orElseThrow(() -> new NotFoundException("Node " + nodeId + " not found"));
        Long structureDealId = structures.findById(node.getOwnershipStructureId())
                .map(OwnershipStructure::getDealId).orElse(null);
        if (!Objects.equals(structureDealId, dealId)) {
            throw new NotFoundException("Node " + nodeId + " not found on deal " + dealId);
        }

        List<Verification> same = verificationsOf(node.getIdentityKey());
        if (same.isEmpty()) return List.of();

        Map<Long, Deal> dealById = deals.findAllById(same.stream().map(Verification::dealId).distinct().toList())
                .stream().collect(Collectors.toMap(Deal::getId, Function.identity()));
        Map<Long, FirmBranch> branchById = branches.findAllById(
                        dealById.values().stream().map(Deal::getFirmBranchId).filter(Objects::nonNull).distinct().toList())
                .stream().collect(Collectors.toMap(FirmBranch::getId, Function.identity()));
        Map<Long, String> addressByProperty = properties.findAllById(
                        dealById.values().stream().map(Deal::getPropertyId).filter(Objects::nonNull).distinct().toList())
                .stream().collect(Collectors.toMap(p -> p.getId(), DealService::formatAddress,
                        (a, b) -> a));
        Map<Long, String> nameByUser = users.findAllById(
                        same.stream().map(v -> v.owner().getVerifiedByUserId()).filter(Objects::nonNull).distinct().toList())
                .stream().collect(Collectors.toMap(User::getId, u -> u.getFullName() == null ? u.getEmail() : u.getFullName(),
                        (a, b) -> a));

        return same.stream()
                .map(v -> {
                    OwnershipNodeFields n = v.owner();
                    Deal d = dealById.get(v.dealId());
                    if (d == null) return null;
                    FirmBranch b = branchById.get(d.getFirmBranchId());
                    // Same reporting entity only, whatever the key says.
                    if (b == null || !Objects.equals(b.getRealEstateFirmId(), firmId)) return null;
                    if (!canRead(d, actor, firmId)) return null;
                    return new VerificationTrailEntryDto(
                            v.nodeId(),
                            d.getPublicId(),
                            d.getReference() != null ? d.getReference() : "#" + d.getPublicId(),
                            d.getPropertyId() == null ? null : addressByProperty.get(d.getPropertyId()),
                            b.getId(),
                            b.getName(),
                            n.getVerificationStatus(),
                            n.getVerifiedAt(),
                            n.getVerifiedByUserId() == null ? null : nameByUser.get(n.getVerifiedByUserId()),
                            d.getId().equals(dealId),
                            v.versionNo());
                })
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(VerificationTrailEntryDto::verifiedAt,
                        Comparator.nullsLast(Comparator.<Instant>reverseOrder())))
                .toList();
    }

    /** One verification: the owner as a deal, or one of its versions, records them. */
    private record Verification(Long dealId, Long nodeId, Integer versionNo, OwnershipNodeFields owner) {
        boolean stands() { return VERIFIED.contains(owner.getVerificationStatus()); }
    }

    /** Each deal's current record, or its newest version's where they are no longer on the deal. */
    private List<Verification> verificationsOf(UUID identity) {
        List<OwnershipNode> live = nodes.findAllByIdentityKey(identity);
        Map<Long, Long> dealIdByStructure = structures.findAllById(
                        live.stream().map(OwnershipNode::getOwnershipStructureId).distinct().toList())
                .stream().collect(Collectors.toMap(OwnershipStructure::getId, OwnershipStructure::getDealId));
        // Verified or not: being on the deal at all is what stops an old version speaking for it.
        Set<Long> stillOn = Set.copyOf(dealIdByStructure.values());

        List<DealVersionNode> past = versionNodes.findAllByIdentityKey(identity);
        Map<Long, DealVersion> versionById = versions.findAllById(
                        past.stream().map(DealVersionNode::getDealVersionId).distinct().toList())
                .stream().collect(Collectors.toMap(DealVersion::getId, Function.identity()));
        Map<Long, Verification> newestByDeal = past.stream()
                .filter(n -> versionById.containsKey(n.getDealVersionId()))
                .map(n -> {
                    DealVersion v = versionById.get(n.getDealVersionId());
                    return new Verification(v.getDealId(), n.getNodeId(), v.getVersionNo(), n);
                })
                .filter(v -> !stillOn.contains(v.dealId()))
                // Twice in one version: the verified one.
                .collect(Collectors.toMap(Verification::dealId, Function.identity(), BinaryOperator.maxBy(
                        Comparator.comparing(Verification::versionNo).thenComparing(Verification::stands))));

        List<Verification> all = new ArrayList<>();
        live.forEach(n -> all.add(new Verification(
                dealIdByStructure.get(n.getOwnershipStructureId()), n.getId(), null, n)));
        all.addAll(newestByDeal.values());
        return all.stream().filter(Verification::stands).toList();
    }

    private boolean canRead(Deal d, UserPrincipal actor, Long firmId) {
        try {
            lifecycle.assertCanRead(d, actor, firmId);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private Long firmOf(Deal deal) {
        return deal.getFirmBranchId() == null ? null
                : branches.findById(deal.getFirmBranchId()).map(FirmBranch::getRealEstateFirmId).orElse(null);
    }

    private static UserPrincipal currentPrincipal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal up) return up;
        throw new nz.amldock.common.exception.BadRequestException("No authenticated user");
    }
}
