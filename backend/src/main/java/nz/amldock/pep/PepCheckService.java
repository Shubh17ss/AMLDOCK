package nz.amldock.pep;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditLogRepository;
import nz.amldock.beneficialowner.BeneficialOwner;
import nz.amldock.beneficialowner.BeneficialOwnerRepository;
import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.common.ratelimit.BilledCall;
import nz.amldock.common.ratelimit.BilledUsageLimit;
import nz.amldock.deal.Deal;
import nz.amldock.deal.DealLifecycleService;
import nz.amldock.deal.DealRepository;
import nz.amldock.deal.version.DealVersion;
import nz.amldock.deal.version.DealVersionNode;
import nz.amldock.deal.version.DealVersionNodeRepository;
import nz.amldock.deal.version.DealVersionPepCheckRepository;
import nz.amldock.deal.version.DealVersionRepository;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.ownership.NodeType;
import nz.amldock.ownership.OwnershipNode;
import nz.amldock.ownership.OwnershipNodeRepository;
import nz.amldock.ownership.OwnershipStructure;
import nz.amldock.ownership.OwnershipStructureRepository;
import nz.amldock.pep.dto.PepCheckDto;
import nz.amldock.pep.dto.PepDossierDto;
import nz.amldock.pep.dto.PepViewDto;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.Collectors;

/**
 * PEP screening as the rest of the application sees it: queue a run when an owner's details
 * change, show an owner's runs, let a reviewer run one or clear a failed one, and fetch the record
 * behind a match.
 *
 * <p>The screening itself happens off the request thread, in {@link PepCheckWorker} driven by
 * {@link PepCheckDispatcher}. Nothing here calls OpenSanctions except {@link #entity}, which a
 * reviewer asks for explicitly and which is served from cache when it can be.
 */
@Service
public class PepCheckService {

    private static final Logger log = LoggerFactory.getLogger(PepCheckService.class);

    /** What a reviewer is told when a run could not complete. The detail stays in the log. */
    static final String INTERNAL_ERROR = "Internal error while running the PEP check. Try running it again.";

    private final PepCheckRepository checks;
    private final PepEntityCacheRepository entityCache;
    private final OpenSanctionsClient client;
    private final PepSettings settings;
    private final OwnershipNodeRepository nodes;
    private final OwnershipStructureRepository structures;
    private final BeneficialOwnerRepository owners;
    private final DealRepository deals;
    private final FirmBranchRepository branches;
    private final DealLifecycleService lifecycle;
    private final UserRepository users;
    private final ObjectMapper json;
    private final PepReferenceData reference;
    private final DealVersionRepository versions;
    private final DealVersionNodeRepository versionNodes;
    private final DealVersionPepCheckRepository versionPepChecks;
    private final AuditLogRepository auditLog;
    private final PepQueryCacheRepository queryCache;
    private final BilledUsageLimit billedUsage;
    /** Records being fetched now, by the id asked for. See {@link #recordFor}. */
    private final ConcurrentMap<String, CompletableFuture<JsonNode>> fetching = new ConcurrentHashMap<>();

    public PepCheckService(PepCheckRepository checks,
                           PepEntityCacheRepository entityCache,
                           OpenSanctionsClient client,
                           PepSettings settings,
                           OwnershipNodeRepository nodes,
                           OwnershipStructureRepository structures,
                           BeneficialOwnerRepository owners,
                           DealRepository deals,
                           FirmBranchRepository branches,
                           DealLifecycleService lifecycle,
                           UserRepository users,
                           ObjectMapper json,
                           PepReferenceData reference,
                           DealVersionRepository versions,
                           DealVersionNodeRepository versionNodes,
                           DealVersionPepCheckRepository versionPepChecks,
                           AuditLogRepository auditLog,
                           PepQueryCacheRepository queryCache,
                           BilledUsageLimit billedUsage) {
        this.checks = checks;
        this.entityCache = entityCache;
        this.client = client;
        this.settings = settings;
        this.nodes = nodes;
        this.structures = structures;
        this.owners = owners;
        this.deals = deals;
        this.branches = branches;
        this.lifecycle = lifecycle;
        this.users = users;
        this.json = json;
        this.reference = reference;
        this.versions = versions;
        this.versionNodes = versionNodes;
        this.versionPepChecks = versionPepChecks;
        this.auditLog = auditLog;
        this.queryCache = queryCache;
        this.billedUsage = billedUsage;
    }

    /* ---------- the automatic trigger ---------- */

    /**
     * Queues a screen for an owner whose details were just written, if they now need one.
     *
     * <p>Called from every path that can change a person's name, date of birth or country of
     * residence, inside that path's transaction, so the run commits with the change or not at all.
     * No permission check: the caller has already made its own, and the OCR worker that calls this
     * has no user at all.
     *
     * <p>It needs one when the owner is an individual with all three details, and those details are
     * not what their latest run asked about. Comparing against the latest run rather than against
     * the values before this write is what makes the rule hold on every path. A save that touches
     * only the phone number asks nothing new; a scan that fills in a date of birth the form left
     * blank does, even though the node's own field was the one that changed.
     *
     * <p>An owner who has had {@code max-checks-per-owner} runs gets no more, and nor does anyone's
     * once the person saving has used up their paid checks for the day. The save itself still goes
     * through; the PEP tab says the result on show is for earlier details.
     */
    @Transactional
    public void onDetailsSaved(OwnershipNode node, BeneficialOwner person) {
        if (!settings.enabled() || node == null || node.getId() == null) return;
        Optional<PepSubject> subject = PepSubject.of(node, person);
        if (subject.isEmpty()) return;
        Optional<PepCheck> latest = checks.findFirstByOwnershipNodeIdAndStatusNotOrderByIdDesc(
                node.getId(), PepCheckStatus.SUPERSEDED);
        if (latest.isPresent() && latest.get().asked(subject.get())) return;
        Long dealId = structures.findById(node.getOwnershipStructureId())
                .map(OwnershipStructure::getDealId)
                .orElse(null);
        if (dealId == null) return;
        if (limitReached(node.getId())) {
            log.warn("PEP check not queued for owner {}: it has had all {} checks",
                    node.getId(), settings.maxChecksPerOwner());
            return;
        }
        // No user means the OCR worker, whose checks the limit on ID scans already bounds.
        Long userId = currentUserIdOrNull();
        if (userId != null && !mayAsk(userId, subject.get())) {
            log.warn("PEP check not queued for owner {}: user {} has none left today", node.getId(), userId);
            return;
        }
        enqueue(dealId, node, subject.get(), PepTrigger.AUTO, userId);
    }

    /**
     * Whether an owner has used up its checks. A run still waiting to start is not counted: a new
     * one replaces it, so the total does not grow.
     */
    private boolean limitReached(Long nodeId) {
        return checks.countByOwnershipNodeIdAndStatusNotIn(nodeId,
                List.of(PepCheckStatus.SUPERSEDED, PepCheckStatus.PENDING)) >= settings.maxChecksPerOwner();
    }

    /** Takes one from the person's paid checks for the day, unless the answer is already here and free. */
    private boolean mayAsk(Long userId, PepSubject subject) {
        Instant freshAfter = Instant.now().minus(settings.cacheTtl());
        return queryCache.findByQueryKey(subject.cacheKey(settings))
                .filter(q -> q.getFetchedAt().isAfter(freshAfter)).isPresent()
                || billedUsage.tryUse(userId, BilledCall.PEP_CHECK);
    }

    /**
     * Writes a PENDING run. Any run for the same owner still waiting to start is superseded: it
     * would ask about details that are no longer the owner's, and pay for it. A run already in
     * progress is left to finish; it is not the latest, so it only adds a line to the history.
     */
    private PepCheck enqueue(Long dealId, OwnershipNode node, PepSubject subject, PepTrigger trigger,
                             Long requestedBy) {
        for (PepCheck waiting : checks.findAllByOwnershipNodeIdAndStatus(node.getId(), PepCheckStatus.PENDING)) {
            waiting.setStatus(PepCheckStatus.SUPERSEDED);
            waiting.setNextAttemptAt(null);
        }
        PepCheck c = new PepCheck();
        c.setDealId(dealId);
        c.setOwnershipNodeId(node.getId());
        c.setBeneficialOwnerId(node.getBeneficialOwnerId());
        c.setQueryName(subject.name());
        c.setQueryDob(subject.dob());
        c.setQueryCountry(subject.country());
        c.setTrigger(trigger);
        c.setRequestedByUserId(requestedBy);
        c.setStatus(PepCheckStatus.PENDING);
        return checks.save(c);
    }

    /* ---------- the PEP tab ---------- */

    @Transactional(readOnly = true)
    public PepViewDto view(Long dealId, Long nodeId) {
        Deal deal = mustLoadDeal(dealId);
        lifecycle.assertCanRead(deal, currentPrincipal(), firmIdFor(deal));
        return viewOf(mustLoadNodeForDeal(deal, nodeId));
    }

    /**
     * One owner's screening as a version of the deal was verified with it. Read only from the
     * version, so nothing that happened since shows, and an owner removed since still has theirs.
     */
    @Transactional(readOnly = true)
    public PepViewDto viewInVersion(Long dealId, Integer versionNo, Long nodeId) {
        Deal deal = mustLoadDeal(dealId);
        lifecycle.assertCanRead(deal, currentPrincipal(), firmIdFor(deal));
        DealVersion version = versions.findByDealIdAndVersionNo(dealId, versionNo)
                .orElseThrow(() -> new NotFoundException("Deal " + dealId + " has no version " + versionNo));
        DealVersionNode owner = versionNodes.findByDealVersionIdAndSourceNodeId(version.getId(), nodeId)
                .orElseThrow(() -> new NotFoundException("Owner " + nodeId + " is not in version " + versionNo));

        List<PepCheckDto> kept = versionPepChecks.findByDealVersionIdAndSourceNodeId(version.getId(), nodeId)
                .map(c -> List.of(toDto(c.getId(), c, namesFor(List.of(c)))))
                .orElse(List.of());
        // Versions from before V84 have no result for an owner who had already been removed.
        boolean lost = kept.isEmpty() && auditLog.existsByEntityTypeAndEntityIdAndActionAndCreatedAtLessThanEqual(
                "OwnershipNode", nodeId, AuditAction.PEP_CHECK_COMPLETED, version.getVerifiedAt());
        return new PepViewDto(settings.enabled(), owner.getNodeType() == NodeType.INDIVIDUAL, List.of(),
                kept.isEmpty() ? null : kept.get(0), kept, lost,
                // About running another check, which a past version never does.
                settings.maxChecksPerOwner(), false, false);
    }

    /**
     * Runs a screen now, at a reviewer's request.
     *
     * <p>Respects the cache like any other run: OpenSanctions refreshes once a day, so a second
     * paid query inside the window would only return the same answer. If a run for this owner is
     * already waiting or in progress, that run is the answer and no second one is queued.
     */
    @Transactional
    public PepViewDto runManual(Long dealId, Long nodeId) {
        Deal deal = mustLoadDeal(dealId);
        UserPrincipal actor = currentPrincipal();
        lifecycle.assertReviewer(deal, actor, firmIdFor(deal));
        if (!settings.enabled()) throw new BadRequestException("PEP screening is not enabled");
        OwnershipNode node = mustLoadNodeForDeal(deal, nodeId);
        if (node.getNodeType() != NodeType.INDIVIDUAL) {
            throw new BadRequestException("Only individuals are screened for PEP");
        }
        BeneficialOwner person = personFor(node);
        PepSubject subject = PepSubject.of(node, person).orElseThrow(() -> new BadRequestException(
                "Add " + String.join(", ", PepSubject.missingFor(node, person)) + " before running a PEP check"));

        boolean inFlight = checks.findFirstByOwnershipNodeIdAndStatusNotOrderByIdDesc(nodeId, PepCheckStatus.SUPERSEDED)
                .map(c -> c.getStatus().inFlight() && c.asked(subject))
                .orElse(false);
        if (!inFlight && limitReached(nodeId)) {
            throw new BadRequestException("This owner has had all " + settings.maxChecksPerOwner()
                    + " PEP checks it can have");
        }
        if (!inFlight) {
            if (!mayAsk(actor.id(), subject)) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "You've run "
                        + billedUsage.perDay(BilledCall.PEP_CHECK)
                        + " PEP checks today. Try again tomorrow, or ask a colleague to run this one.");
            }
            enqueue(deal.getId(), node, subject, PepTrigger.MANUAL, actor.id());
        }
        return viewOf(node);
    }

    /**
     * Clears a failed screen by hand.
     *
     * <p>Only the owner's latest run, and only while it stands as FAILED: clearing an older run
     * would say nothing about the person as they are now, and a run that passed or errored has
     * nothing to clear. The note is the reviewer's reason and is kept with the run.
     */
    @Transactional
    public PepViewDto override(Long dealId, Long nodeId, Long checkId, String note) {
        Deal deal = mustLoadDeal(dealId);
        UserPrincipal actor = currentPrincipal();
        lifecycle.assertReviewer(deal, actor, firmIdFor(deal));
        OwnershipNode node = mustLoadNodeForDeal(deal, nodeId);
        PepCheck latest = checks.findFirstByOwnershipNodeIdAndStatusNotOrderByIdDesc(nodeId, PepCheckStatus.SUPERSEDED)
                .orElseThrow(() -> new NotFoundException("No PEP check has run for this owner"));
        if (!latest.getId().equals(checkId)) {
            throw new BadRequestException("Only the latest PEP check can be overridden");
        }
        if (latest.getStatus() != PepCheckStatus.FAILED) {
            throw new BadRequestException("Only a failed PEP check can be overridden");
        }
        String trimmed = note == null ? "" : note.trim();
        if (trimmed.length() < 3) throw new BadRequestException("A note is required to override a PEP check");
        latest.setStatus(PepCheckStatus.OVERRIDDEN);
        latest.setOverrideByUserId(actor.id());
        latest.setOverrideNote(trimmed);
        latest.setOverrideAt(Instant.now());
        return viewOf(node);
    }

    /**
     * The full OpenSanctions record behind one of this owner's matches.
     *
     * <p>For the current deal only. This is the record as OpenSanctions has it today, so a past
     * version shows the summary it kept of each match instead.
     *
     * <p>Only an id that one of this owner's runs actually matched. Without that rule this endpoint
     * would let anyone who can read a deal look up any record on our API key.
     *
     * <p>Not transactional: the upstream call must not hold a connection. The cache write is its
     * own short transaction.
     */
    public PepDossierDto entity(Long dealId, Long nodeId, String entityId) {
        Deal deal = mustLoadDeal(dealId);
        lifecycle.assertCanRead(deal, currentPrincipal(), firmIdFor(deal));
        mustLoadNodeForDeal(deal, nodeId);
        boolean matched = checks.findAllByOwnershipNodeIdAndStatusNotOrderByIdDesc(nodeId, PepCheckStatus.SUPERSEDED)
                .stream()
                .anyMatch(c -> PepMatches.names(c.getMatches(), entityId, json));
        if (!matched) throw new NotFoundException("Record " + entityId + " is not one of this owner's matches");

        JsonNode record = recordFor(entityId, currentPrincipal().id());
        return new PepDossierBuilder(reference, LocalDate.now()).build(record.get("entity"),
                record.hasNonNull("statements") ? record.get("statements") : null);
    }

    /**
     * The record as it came over the wire: {@code {entity, statements}}, with null statements when
     * they could not be fetched. Not the dossier, so a change to how that is put together, or a
     * fresher dataset catalog, applies at once.
     *
     * <p>Fetching {@code entity} is paid for, so requests for one record that arrive together share
     * one fetch, and only the first counts against anyone's day (audit finding 69).
     */
    private JsonNode recordFor(String entityId, Long userId) {
        while (true) {
            JsonNode cached = cachedRecord(entityId);
            if (cached != null && cached.hasNonNull("statements")) return cached;

            CompletableFuture<JsonNode> mine = new CompletableFuture<>();
            CompletableFuture<JsonNode> theirs = fetching.putIfAbsent(entityId, mine);
            if (theirs == null) {
                try {
                    JsonNode record = fetchRecord(entityId, userId);
                    mine.complete(record);
                    return record;
                } catch (RuntimeException | Error e) {
                    mine.completeExceptionally(e);
                    throw e;
                } finally {
                    fetching.remove(entityId, mine);
                }
            }
            try {
                return theirs.join();
            } catch (CompletionException e) {
                // Whoever went first had none left today. That says nothing about this person.
                if (e.getCause() instanceof ApiException a && a.getStatus() == HttpStatus.TOO_MANY_REQUESTS) continue;
                if (e.getCause() instanceof RuntimeException r) throw r;
                throw e;
            }
        }
    }

    /** A record younger than the cache window, or null. */
    private JsonNode cachedRecord(String entityId) {
        Instant freshAfter = Instant.now().minus(settings.cacheTtl());
        return entityCache.findById(entityId)
                .filter(e -> e.getFetchedAt().isAfter(freshAfter))
                .map(e -> {
                    try {
                        JsonNode payload = json.readTree(e.getPayload());
                        // A row from before statements were fetched has no "entity" key.
                        return payload.has("entity") ? payload : null;
                    } catch (Exception ex) {
                        log.warn("Unreadable cached PEP entity {}; fetching again", entityId, ex);
                        return null;
                    }
                })
                .orElse(null);
    }

    private JsonNode fetchRecord(String entityId, Long userId) {
        // Again, now that nobody else is fetching it: they may have finished a moment ago.
        JsonNode cached = cachedRecord(entityId);
        if (cached != null && cached.hasNonNull("statements")) return cached;

        JsonNode entity = cached == null ? fetchEntity(entityId, userId) : cached.get("entity");
        String canonical = entity.path("id").asText(entityId);

        // Provenance is a bonus, not the record: without it the dossier still answers why the person
        // was flagged. So the paid half is kept either way, and the next look asks only for the rest.
        JsonNode statements = null;
        try {
            statements = client.statements(canonical);
        } catch (OpenSanctionsException e) {
            log.warn("Could not fetch OpenSanctions statements for {}: {}", canonical, e.getMessage());
            if (cached != null) return cached;
        }

        ObjectNode payload = json.createObjectNode();
        payload.set("entity", entity);
        payload.set("statements", statements);
        // The age is the entity's. Filling in its statements later must not make it look newer.
        Instant fetchedAt = cached == null ? Instant.now()
                : entityCache.findById(entityId).map(PepEntityCache::getFetchedAt).orElseGet(Instant::now);
        entityCache.upsert(entityId, canonical, payload.toString(), fetchedAt);
        if (!canonical.equals(entityId)) entityCache.upsert(canonical, canonical, payload.toString(), fetchedAt);
        return payload;
    }

    private JsonNode fetchEntity(String entityId, Long userId) {
        if (!billedUsage.tryUse(userId, BilledCall.PEP_LOOKUP)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "You've opened "
                    + billedUsage.perDay(BilledCall.PEP_LOOKUP) + " PEP records today. Try again tomorrow.");
        }
        try {
            return client.entity(entityId);
        } catch (OpenSanctionsException e) {
            log.warn("Could not fetch OpenSanctions entity {}: {}", entityId, e.getMessage());
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Internal error while loading this record. Try again.");
        }
    }

    /* ---------- assembling the view ---------- */

    private PepViewDto viewOf(OwnershipNode node) {
        boolean individual = node.getNodeType() == NodeType.INDIVIDUAL;
        BeneficialOwner person = individual ? personFor(node) : null;
        List<String> missing = individual ? PepSubject.missingFor(node, person) : List.of();
        List<PepCheck> runs = checks.findAllByOwnershipNodeIdAndStatusNotOrderByIdDesc(
                node.getId(), PepCheckStatus.SUPERSEDED);

        Map<Long, String> names = namesFor(runs);
        List<PepCheckDto> history = runs.stream().map(c -> toDto(c.getId(), c, names)).toList();
        // A detail cleared since the run counts as a change too, hence the fallback to true.
        boolean outOfDate = individual && !runs.isEmpty()
                && PepSubject.of(node, person).map(now -> !runs.get(0).asked(now)).orElse(true);
        return new PepViewDto(settings.enabled(), individual, missing,
                history.isEmpty() ? null : history.get(0), history, false,
                settings.maxChecksPerOwner(), individual && limitReached(node.getId()), outOfDate);
    }

    /** Who asked for each run and who cleared it, by user id. */
    private Map<Long, String> namesFor(List<? extends PepCheckFields> runs) {
        Set<Long> userIds = new HashSet<>();
        for (PepCheckFields c : runs) {
            if (c.getRequestedByUserId() != null) userIds.add(c.getRequestedByUserId());
            if (c.getOverrideByUserId() != null) userIds.add(c.getOverrideByUserId());
        }
        return userIds.isEmpty() ? Map.of()
                : users.findAllById(userIds).stream()
                        .collect(Collectors.toMap(User::getId, u -> u.getFullName() != null ? u.getFullName() : u.getEmail()));
    }

    private PepCheckDto toDto(Long id, PepCheckFields c, Map<Long, String> names) {
        JsonNode matches = null;
        if (c.getMatches() != null) {
            try {
                matches = json.readTree(c.getMatches());
            } catch (Exception e) {
                log.warn("Unreadable matches on PEP check {}", id, e);
            }
        }
        return new PepCheckDto(
                id, c.getStatus(), c.getTrigger(),
                nameOf(names, c.getRequestedByUserId()),
                c.getCreatedAt(), c.getCompletedAt(), c.isCacheHit(),
                c.getQueryName(), c.getQueryDob(), c.getQueryCountry(),
                c.getMatchCount(), matches,
                c.getStatus() == PepCheckStatus.ERROR ? INTERNAL_ERROR : null,
                nameOf(names, c.getOverrideByUserId()), c.getOverrideNote(), c.getOverrideAt());
    }

    /** Null-safe: an immutable map refuses a null key, and a run queued by the OCR worker has no user. */
    private static String nameOf(Map<Long, String> names, Long userId) {
        return userId == null ? null : names.get(userId);
    }

    /* ---------- loading and scoping ---------- */

    private Deal mustLoadDeal(Long dealId) {
        return deals.findById(dealId).orElseThrow(() -> new NotFoundException("Deal " + dealId + " not found"));
    }

    private OwnershipNode mustLoadNodeForDeal(Deal deal, Long nodeId) {
        OwnershipNode n = nodes.findById(nodeId)
                .orElseThrow(() -> new NotFoundException("Node " + nodeId + " not found"));
        Long nodeDeal = structures.findById(n.getOwnershipStructureId())
                .map(OwnershipStructure::getDealId)
                .orElse(null);
        if (!deal.getId().equals(nodeDeal)) {
            throw new BadRequestException("Node " + nodeId + " does not belong to deal " + deal.getId());
        }
        return n;
    }

    private BeneficialOwner personFor(OwnershipNode n) {
        return n.getBeneficialOwnerId() == null ? null : owners.findById(n.getBeneficialOwnerId()).orElse(null);
    }

    private Long firmIdFor(Deal deal) {
        return branches.findById(deal.getFirmBranchId()).map(FirmBranch::getRealEstateFirmId).orElse(null);
    }

    private static UserPrincipal currentPrincipal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal up) return up;
        throw new BadRequestException("No authenticated user");
    }

    private static Long currentUserIdOrNull() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof UserPrincipal up ? up.id() : null;
    }
}
