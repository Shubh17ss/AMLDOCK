package nz.amldock.eiv;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.beneficialowner.BeneficialOwner;
import nz.amldock.beneficialowner.BeneficialOwnerRepository;
import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.common.ratelimit.BilledCall;
import nz.amldock.common.ratelimit.BilledUsageLimit;
import nz.amldock.deal.Deal;
import nz.amldock.deal.DealLifecycleService;
import nz.amldock.deal.DealRepository;
import nz.amldock.document.DocumentRepository;
import nz.amldock.document.DocumentStatus;
import nz.amldock.eiv.dto.EivCheckDto;
import nz.amldock.eiv.dto.EivViewDto;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.ownership.NodeType;
import nz.amldock.ownership.OwnershipNode;
import nz.amldock.ownership.OwnershipNodeRepository;
import nz.amldock.ownership.OwnershipStructure;
import nz.amldock.ownership.OwnershipStructureRepository;
import nz.amldock.ownership.StructureSide;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Remote identity checks as the deal's people see them: make a link for an owner, and read what
 * came back. Collecting the results happens off the request thread, in {@link EivCheckWorker}.
 */
@Service
public class EivCheckService {

    private static final Logger log = LoggerFactory.getLogger(EivCheckService.class);

    private final EivCheckRepository checks;
    private final EivClient client;
    private final EivSettings settings;
    private final OwnershipNodeRepository nodes;
    private final OwnershipStructureRepository structures;
    private final BeneficialOwnerRepository owners;
    private final DealRepository deals;
    private final FirmBranchRepository branches;
    private final DealLifecycleService lifecycle;
    private final DocumentRepository documents;
    private final UserRepository users;
    private final BilledUsageLimit billedUsage;
    private final AuditService audit;
    private final TransactionTemplate tx;

    public EivCheckService(EivCheckRepository checks,
                           EivClient client,
                           EivSettings settings,
                           OwnershipNodeRepository nodes,
                           OwnershipStructureRepository structures,
                           BeneficialOwnerRepository owners,
                           DealRepository deals,
                           FirmBranchRepository branches,
                           DealLifecycleService lifecycle,
                           DocumentRepository documents,
                           UserRepository users,
                           BilledUsageLimit billedUsage,
                           AuditService audit,
                           PlatformTransactionManager transactions) {
        this.checks = checks;
        this.client = client;
        this.settings = settings;
        this.nodes = nodes;
        this.structures = structures;
        this.owners = owners;
        this.deals = deals;
        this.branches = branches;
        this.lifecycle = lifecycle;
        this.documents = documents;
        this.users = users;
        this.billedUsage = billedUsage;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
    }

    @Transactional(readOnly = true)
    public EivViewDto view(Long dealId, Long nodeId) {
        Deal deal = mustLoadDeal(dealId);
        lifecycle.assertCanRead(deal, currentPrincipal(), firmIdFor(deal));
        return viewOf(deal, mustLoadNodeForDeal(deal, nodeId));
    }

    /**
     * Makes a link for one owner. Any earlier link of theirs stops working.
     *
     * <p>Not transactional as a whole: the call to the EIV service must not hold a connection. So
     * the permission check runs on both sides of it, in case the deal was closed meanwhile.
     */
    public EivViewDto createLink(Long dealId, Long nodeId) {
        if (!settings.enabled()) throw new BadRequestException("Remote identity checks are not enabled");
        UserPrincipal actor = currentPrincipal();
        tx.executeWithoutResult(t -> {
            assertMayCreate(mustLoadDeal(dealId), nodeId);
            if (!billedUsage.tryUse(actor.id(), BilledCall.EIV_LINK)) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "You've made "
                        + billedUsage.perDay(BilledCall.EIV_LINK)
                        + " identity check links today. Try again tomorrow, or ask a colleague to make this one.");
            }
        });

        EivClient.Link link;
        try {
            link = client.create("amldock-" + dealId + "-" + nodeId);
        } catch (EivException e) {
            log.warn("Could not create an EIV link for owner {}", nodeId, e);
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Could not create the link. Try again in a moment.");
        }

        try {
            return tx.execute(t -> save(dealId, nodeId, link, actor.id()));
        } catch (RuntimeException e) {
            // Nobody will ever see this link. If this fails too, it runs out within the hour.
            try {
                client.delete(link.id());
            } catch (EivException ignored) {
                log.warn("Could not withdraw unused EIV check {}", link.id());
            }
            throw e;
        }
    }

    private EivViewDto save(Long dealId, Long nodeId, EivClient.Link link, Long userId) {
        checks.lockOwner(nodeId).orElseThrow(() -> new NotFoundException("Node " + nodeId + " not found"));
        Deal deal = mustLoadDeal(dealId);
        OwnershipNode node = assertMayCreate(deal, nodeId);
        Instant now = Instant.now();
        checks.findByOwnershipNodeIdAndStatus(nodeId, EivCheckStatus.PENDING).ifPresent(earlier -> {
            earlier.settle(EivCheckStatus.CANCELLED, now);
            // Written before the new row, which the one-working-link index would otherwise refuse.
            checks.saveAndFlush(earlier);
            audit.record(AuditAction.EIV_CHECK_CANCELLED, "OwnershipNode", nodeId,
                    "Remote identity check link for \"" + earlier.getSubjectName() + "\" replaced by a new one");
        });
        checks.save(new EivCheck(dealId, nodeId, node.getDisplayName(), dateOfBirth(node), userId, link, now));
        audit.record(AuditAction.EIV_LINK_CREATED, "OwnershipNode", nodeId,
                "Created a remote identity check link for \"" + node.getDisplayName() + "\"");
        return viewOf(deal, node);
    }

    private OwnershipNode assertMayCreate(Deal deal, Long nodeId) {
        lifecycle.assertEditable(deal, currentPrincipal(), firmIdFor(deal));
        OwnershipNode node = mustLoadNodeForDeal(deal, nodeId);
        if (!eligible(deal, node)) {
            throw new BadRequestException("A remote identity check needs an individual on the client's side of the deal");
        }
        return node;
    }

    /** The other party is recorded after sign-off and is not part of it. */
    private boolean eligible(Deal deal, OwnershipNode node) {
        return node.getNodeType() == NodeType.INDIVIDUAL && structures.findById(node.getOwnershipStructureId())
                .filter(s -> s.getSide() == StructureSide.subjectOf(deal.getTransactionType())).isPresent();
    }

    private EivViewDto viewOf(Deal deal, OwnershipNode node) {
        boolean mayCreate = settings.enabled() && eligible(deal, node) && mayEdit(deal);
        List<EivCheck> found = checks.findAllByOwnershipNodeIdOrderByIdDesc(node.getId());

        Map<Long, String> names = users.findAllById(found.stream().map(EivCheck::getRequestedByUserId)
                        .collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(User::getId, EivCheckService::nameOf));
        Set<Long> reports = documents.findAllById(found.stream().map(EivCheck::getDocumentId)
                        .filter(java.util.Objects::nonNull).toList()).stream()
                .filter(d -> d.getStatus() == DocumentStatus.ACTIVE).map(d -> d.getId()).collect(Collectors.toSet());

        List<EivCheckDto> history = found.stream().map(c -> new EivCheckDto(
                c.getId(), c.getStatus(), c.getSubjectName(), names.get(c.getRequestedByUserId()), c.getCreatedAt(),
                mayCreate && c.getLinkExpiresAt().isAfter(Instant.now()) ? c.getLinkUrl() : null,
                c.getLinkExpiresAt(), c.getCompletedAt(), c.getOutcome(),
                c.getReasons() == null ? List.of() : c.getReasons(), c.getDetectedIdType(),
                c.getLivenessScore(), c.getFaceMatchScore(), c.getFaceMatchBand(), c.getConsentedAt(),
                c.getIdVerification(),
                c.getDocumentId() != null && reports.contains(c.getDocumentId()) ? c.getDocumentId() : null)).toList();
        return new EivViewDto(settings.enabled(), mayCreate, history.isEmpty() ? null : history.getFirst(), history);
    }

    private boolean mayEdit(Deal deal) {
        try {
            lifecycle.assertEditable(deal, currentPrincipal(), firmIdFor(deal));
            return true;
        } catch (ApiException refused) {
            return false;
        }
    }

    /** The node's, or the person's behind it: the same rule PEP screening reads by. */
    private LocalDate dateOfBirth(OwnershipNode node) {
        if (node.getDateOfBirth() != null || node.getBeneficialOwnerId() == null) return node.getDateOfBirth();
        return owners.findById(node.getBeneficialOwnerId()).map(BeneficialOwner::getDateOfBirth).orElse(null);
    }

    static String nameOf(User user) {
        return user.getFullName() != null ? user.getFullName() : user.getEmail();
    }

    private Deal mustLoadDeal(Long dealId) {
        return deals.findById(dealId).orElseThrow(() -> new NotFoundException("Deal " + dealId + " not found"));
    }

    private OwnershipNode mustLoadNodeForDeal(Deal deal, Long nodeId) {
        OwnershipNode n = nodes.findById(nodeId)
                .orElseThrow(() -> new NotFoundException("Node " + nodeId + " not found"));
        Long nodeDeal = structures.findById(n.getOwnershipStructureId()).map(OwnershipStructure::getDealId).orElse(null);
        if (!deal.getId().equals(nodeDeal)) {
            throw new BadRequestException("Node " + nodeId + " does not belong to deal " + deal.getId());
        }
        return n;
    }

    private Long firmIdFor(Deal deal) {
        return branches.findById(deal.getFirmBranchId()).map(FirmBranch::getRealEstateFirmId).orElse(null);
    }

    private static UserPrincipal currentPrincipal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal up) return up;
        throw new ForbiddenException("Not authenticated");
    }
}
