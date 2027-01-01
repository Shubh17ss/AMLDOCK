package nz.amldock.ownership;

import nz.amldock.beneficialowner.BeneficialOwner;
import nz.amldock.beneficialowner.BeneficialOwnerFields;
import nz.amldock.beneficialowner.BeneficialOwnerRepository;
import nz.amldock.beneficialowner.DealBeneficialOwner;
import nz.amldock.beneficialowner.DealBeneficialOwnerRepository;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.deal.Deal;
import nz.amldock.deal.DealLifecycleService;
import nz.amldock.deal.DealRepository;
import nz.amldock.deal.DealRiskService;
import nz.amldock.deal.version.DealVersionNode;
import nz.amldock.deal.version.DealVersionOwnerReader;
import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.document.Document;
import nz.amldock.document.DocumentFields;
import nz.amldock.document.DocumentRepository;
import nz.amldock.document.DocumentStatus;
import nz.amldock.document.DocumentType;
import nz.amldock.document.OcrStatus;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.ownership.dto.CreateEdgeRequest;
import nz.amldock.ownership.dto.CreateNodeRequest;
import nz.amldock.ownership.dto.EdgeDto;
import nz.amldock.ownership.dto.NodeDto;
import nz.amldock.ownership.dto.PersonDto;
import nz.amldock.ownership.dto.PersonPatch;
import nz.amldock.ownership.dto.ReorderRequest;
import nz.amldock.ownership.dto.TreeDto;
import nz.amldock.ownership.dto.UpdateEdgeRequest;
import nz.amldock.ownership.dto.UpdateNodeRequest;
import nz.amldock.ownership.dto.VerifyNodeRequest;
import nz.amldock.pep.PepCheckService;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

@Service
public class OwnershipService {

    private final OwnershipStructureRepository structures;
    private final OwnershipNodeRepository nodes;
    private final OwnershipEdgeRepository edges;
    private final DealRepository deals;
    private final FirmBranchRepository branches;
    private final DealLifecycleService lifecycle;
    // The repositories rather than BeneficialOwnerService: that service already depends on this
    // one (extraction creates nodes through it), and a constructor cycle fails at startup.
    private final BeneficialOwnerRepository owners;
    private final DealBeneficialOwnerRepository ownerLinks;
    // Repositories only inside DealRiskService, so this direction adds no constructor cycle.
    private final DealRiskService risk;
    // The three leaves DocumentService is built from, rather than DocumentService itself: it
    // depends on BeneficialOwnerService, which depends on this class, and that cycle fails at
    // startup. Only used by the cascade delete — see stripDocuments for why the soft-delete path
    // in DocumentService would be the wrong call here anyway.
    private final DocumentRepository documents;
    private final FileStorageService storage;
    private final AuditService audit;
    // Only to put a name on a verification byline. Read-only, and tolerant of the account having
    // gone since - see nameOf.
    private final UserRepository users;
    // Only to ask whether a past version still refers to a document's stored file before the
    // cascade delete removes it (C-09). A repository, so no constructor cycle.
    private final nz.amldock.deal.version.DealVersionDocumentRepository versionDocuments;
    private final VerificationReset verificationReset;
    private final OwnershipSubtree subtree;
    // Reads an owner back out of a past version, for a copy. Repositories only, so no cycle.
    private final DealVersionOwnerReader pastOwners;
    private final PepCheckService pepChecks;

    public OwnershipService(OwnershipStructureRepository structures,
                            OwnershipNodeRepository nodes,
                            OwnershipEdgeRepository edges,
                            DealRepository deals,
                            FirmBranchRepository branches,
                            DealLifecycleService lifecycle,
                            BeneficialOwnerRepository owners,
                            DealBeneficialOwnerRepository ownerLinks,
                            DealRiskService risk,
                            DocumentRepository documents,
                            FileStorageService storage,
                            AuditService audit,
                            UserRepository users,
                            nz.amldock.deal.version.DealVersionDocumentRepository versionDocuments,
                            VerificationReset verificationReset,
                            OwnershipSubtree subtree,
                            DealVersionOwnerReader pastOwners,
                            PepCheckService pepChecks) {
        this.structures = structures;
        this.nodes = nodes;
        this.edges = edges;
        this.deals = deals;
        this.branches = branches;
        this.lifecycle = lifecycle;
        this.owners = owners;
        this.ownerLinks = ownerLinks;
        this.risk = risk;
        this.documents = documents;
        this.storage = storage;
        this.audit = audit;
        this.users = users;
        this.versionDocuments = versionDocuments;
        this.verificationReset = verificationReset;
        this.subtree = subtree;
        this.pastOwners = pastOwners;
        this.pepChecks = pepChecks;
    }

    /* ---------- queries ---------- */

    @Transactional
    public TreeDto getTree(Long dealId) {
        return getTree(dealId, null);
    }

    /**
     * One side's tree, the client's when {@code side} is null. The client's is created on first
     * read, as it always has been; the counterparty's is not, because reading a deal that has not
     * closed must not leave a structure behind for a party that may never exist. Its first owner
     * creates it.
     */
    @Transactional
    public TreeDto getTree(Long dealId, StructureSide side) {
        Deal deal = assertReadable(dealId);
        StructureSide subject = StructureSide.subjectOf(deal.getTransactionType());
        if (side != null && side != subject) {
            return structures.findByDealIdAndSide(deal.getId(), side)
                    .map(this::loadTree)
                    .orElseGet(() -> emptyTree(deal));
        }
        OwnershipStructure structure = structures.findSubjectOf(deal)
                .orElseGet(() -> createEmptyStructure(deal.getId(), subject));
        return loadTree(structure);
    }

    @Transactional(readOnly = true)
    public TreeDto previewTree(Long dealId) {
        Deal deal = assertReadable(dealId);
        OwnershipStructure structure = structures.findSubjectOf(deal).orElse(null);
        if (structure == null) {
            return emptyTree(deal);
        }
        return loadTree(structure);
    }

    private static TreeDto emptyTree(Deal deal) {
        return new TreeDto(null, deal.getId(), null, null, List.of(), List.of());
    }

    /* ---------- node CRUD ---------- */

    @Transactional
    public NodeDto createNode(Long dealId, CreateNodeRequest req) {
        return createNode(dealId, null, req);
    }

    @Transactional
    public NodeDto createNode(Long dealId, StructureSide requestedSide, CreateNodeRequest req) {
        Deal deal = assertWritable(dealId, requestedSide);
        StructureSide side = sideOrSubject(deal, requestedSide);
        OwnershipStructure structure = structures.findByDealIdAndSide(deal.getId(), side)
                .orElseGet(() -> createEmptyStructure(deal.getId(), side));

        OwnershipNode n = new OwnershipNode();
        n.setOwnershipStructureId(structure.getId());
        n.setNodeType(req.nodeType());
        n.setDisplayName(req.displayName());
        // Null and empty are the same thing on create: nobody has said. The set is never null on
        // the node, so there is no third state for the form to land in.
        n.setPersonRoles(req.personRoles() == null ? java.util.Set.of() : req.personRoles());
        n.setReference(req.reference());
        n.setNotes(req.notes());
        n.setPropertyPercentage(normalisePercentage(req.propertyPercentage()));
        // Verification stays at the entity's unverified default: it is granted by verifyNode, or
        // read off the source by copyOwner, never claimed by a caller.
        applyNodeFields(n, req.dateOfBirth(), req.idDocumentType(), req.idDocumentNumber(), req.idDocumentCountry(),
                req.businessNumber(), req.companyNumber(), req.incorporationDate(), req.registeredOffice(),
                req.trustName(), req.trustDeedDocumentId(), req.settlorName(), req.extraJson());
        applyEntityFields(n, req.jurisdictionCountry(), req.companyHasConstitution(),
                req.nomineeStatus(), req.companyComplexOwnership(),
                req.companyPersonalAssets(), req.companyNewDeveloper(),
                req.trustType(), req.trustDiscretionary(), req.trustHoldingComplexity(),
                req.sourceOfFunds());

        // Every individual has a person record, whether they arrived through a scanned ID or by
        // hand: the shared contact and background fields live there, so a node without one has
        // nowhere to put an email address and the form would silently discard it.
        BeneficialOwner person = null;
        if (req.nodeType() == NodeType.INDIVIDUAL) {
            person = createPersonFor(deal, req.displayName());
            n.setBeneficialOwnerId(person.getId());
            applyPersonPatch(person, req.person());
        }

        // A copy from the owner picker is the same person or entity as its source, so it carries
        // the source's identity: that is what links their verifications across deals. Only within
        // one firm — a person record never crosses reporting entities.
        if (req.copyDocumentsFromNodeId() != null) {
            inheritIdentity(deal, n, req.copyDocumentsFromNodeId());
        }

        OwnershipNode savedNode = nodes.save(n);
        // Queues a PEP screen if the form already carried all three details it needs.
        pepChecks.onDetailsSaved(savedNode, person);
        if (req.copyDocumentsFromNodeId() != null) {
            copyDocumentsOnto(deal, savedNode, req.copyDocumentsFromNodeId());
        }

        NodeDto created = NodeDto.from(savedNode, person == null ? null : PersonDto.from(person));
        recomputeRiskFor(deal, side);
        return created;
    }

    /**
     * What a copy made: the new owner at the top, how many came with it, and where from.
     *
     * @param ownersBeneath the owners copied beneath it
     * @param sourceDealId  the deal they were copied from, for the audit trail
     * @param sourceVersionNo the version of that deal they were read from; null for the live deal
     */
    public record CopiedOwner(NodeDto node, int ownersBeneath, Long sourceDealId, Integer sourceVersionNo) {}

    /** An owner to copy and what hangs off it, read from a live deal or from a past version of one. */
    private record CopySource(Deal deal, Integer versionNo, OwnershipSubtree.Walk walk,
                              Function<OwnershipNodeFields, BeneficialOwnerFields> person,
                              Function<OwnershipNodeFields, List<? extends DocumentFields>> documents,
                              Function<OwnershipNodeFields, UUID> identity) {}

    /**
     * Copies an owner from another of the firm's deals onto this one, with everyone beneath it: a
     * company with its shareholders, a trust with its trustees, and theirs in turn.
     *
     * <p><strong>A copy, never a link.</strong> Every owner gets a new node, an individual a new
     * person record, and every document a new object in the bucket, so nothing done on this deal
     * can reach back into the other. What links them is {@code identity_key}, which each copy takes
     * from its source: that is how the firm can still tell it is the same company.
     *
     * <p>What travels is who the owners are: their details, their roles, their verification and
     * the evidence behind it, and how they hold one another (each share and role). What stays behind
     * is where the owner stood on the other deal: its share of that property, its notes and
     * reference. The verification keeps who granted it, when, and the reason for an exception: it is
     * still that decision, and the owner's verification trail shows the deal it was taken on. It is
     * read off the source here, never taken from the caller.
     *
     * <p>Within one reporting entity only. Owner records never cross entities.
     */
    @Transactional
    public CopiedOwner copyOwner(Long dealId, StructureSide requestedSide, Long sourceNodeId) {
        Deal deal = assertWritable(dealId, requestedSide);
        StructureSide side = sideOrSubject(deal, requestedSide);
        OwnershipNode sourceRoot = nodes.findById(sourceNodeId)
                .orElseThrow(() -> new NotFoundException("Owner " + sourceNodeId + " not found"));
        OwnershipStructure sourceStructure = structures.findById(sourceRoot.getOwnershipStructureId())
                .orElseThrow(() -> new NotFoundException("Structure for node " + sourceNodeId + " not found"));
        // Refuses a deal this caller cannot read, so ids from elsewhere cannot be fished for.
        Deal sourceDeal = assertReadable(sourceStructure.getDealId());
        assertSameEntity(sourceDeal, deal);
        return copyFrom(new CopySource(sourceDeal, null, subtree.below(sourceRoot),
                this::personFor, this::documentsOn, n -> ((OwnershipNode) n).getIdentityKey()), deal, side);
    }

    /**
     * {@link #copyOwner}, for an owner as a past verified version of a deal recorded them: someone
     * since removed from that deal, or renamed on it. Everything is read from the version, so the
     * copy is what was signed off rather than whatever the live deal says now.
     */
    @Transactional
    public CopiedOwner copyPastOwner(Long dealId, StructureSide requestedSide, Long versionNodeId) {
        Deal deal = assertWritable(dealId, requestedSide);
        StructureSide side = sideOrSubject(deal, requestedSide);
        DealVersionOwnerReader.PastOwner past = pastOwners.read(versionNodeId);
        // A version is as readable as its deal; the reader itself checks nothing.
        Deal sourceDeal = assertReadable(past.dealId());
        assertSameEntity(sourceDeal, deal);
        return copyFrom(new CopySource(sourceDeal, past.version().getVersionNo(), past.walk(),
                past::personOf, past::documentsOf, n -> ((DealVersionNode) n).getIdentityKey()), deal, side);
    }

    private void assertSameEntity(Deal sourceDeal, Deal deal) {
        if (!Objects.equals(firmIdFor(sourceDeal), firmIdFor(deal))) {
            throw new BadRequestException("Owners can only be copied from deals of the same reporting entity");
        }
    }

    private CopiedOwner copyFrom(CopySource source, Deal deal, StructureSide side) {
        OwnershipStructure structure = structures.findByDealIdAndSide(deal.getId(), side)
                .orElseGet(() -> createEmptyStructure(deal.getId(), side));

        OwnershipSubtree.Walk walk = source.walk();
        Long rootId = walk.root().getNodeId();

        // Owners first, so every edge has both of its ends to point at.
        Map<Long, OwnershipNode> copies = new LinkedHashMap<>();
        BeneficialOwner rootPerson = null;
        for (OwnershipNodeFields src : walk.nodes()) {
            OwnershipNode n = new OwnershipNode();
            n.setOwnershipStructureId(structure.getId());
            copyDetails(src, n);
            // None on a version taken before identities were kept there: the copy then has its own.
            UUID identity = source.identity().apply(src);
            if (identity != null) n.setIdentityKey(identity);
            BeneficialOwner person = null;
            if (src.getNodeType() == NodeType.INDIVIDUAL) {
                person = createPersonFor(deal, src.getDisplayName());
                copyPerson(source.person().apply(src), person);
                n.setBeneficialOwnerId(person.getId());
                if (src.getNodeId().equals(rootId)) rootPerson = person;
            }
            OwnershipNode saved = nodes.save(n);
            copies.put(src.getNodeId(), saved);
            // A copy is screened on its own deal like any new owner. Its details are its source's,
            // so inside the cache window this costs no query.
            pepChecks.onDetailsSaved(saved, person);
        }
        for (OwnershipEdgeFields e : walk.edges()) {
            OwnershipEdge c = new OwnershipEdge();
            c.setParentNodeId(copies.get(e.getParentNodeId()).getId());
            c.setChildNodeId(copies.get(e.getChildNodeId()).getId());
            c.setPercentage(e.getPercentage());
            c.setRole(e.getRole());
            c.setSortOrder(e.getSortOrder());
            edges.save(c);
        }
        // Then the evidence. A trust's deed is one of its own documents; the copy points at its own
        // copy of the deed, never at the file on the other deal.
        for (OwnershipNodeFields src : walk.nodes()) {
            OwnershipNode copy = copies.get(src.getNodeId());
            Map<Long, Long> copiedDocuments = copyDocuments(
                    source.documents().apply(src), source.deal(), source.versionNo(), deal, copy);
            if (src.getTrustDeedDocumentId() != null) {
                copy.setTrustDeedDocumentId(copiedDocuments.get(src.getTrustDeedDocumentId()));
            }
        }

        recomputeRiskFor(deal, side);
        OwnershipNode root = copies.get(rootId);
        return new CopiedOwner(NodeDto.from(root, rootPerson == null ? null : PersonDto.from(rootPerson),
                nameOf(root.getVerifiedByUserId())),
                copies.size() - 1, source.deal().getId(), source.versionNo());
    }

    /** Who the owner is, read straight off the source. Not where it sat: share, notes, reference. */
    private static void copyDetails(OwnershipNodeFields src, OwnershipNode n) {
        n.setNodeType(src.getNodeType());
        n.setDisplayName(src.getDisplayName());
        n.setPersonRoles(src.getPersonRoles() == null ? java.util.Set.of() : java.util.Set.copyOf(src.getPersonRoles()));
        n.setVerificationStatus(src.getVerificationStatus());
        n.setVerificationNotes(src.getVerificationNotes());
        n.setVerifiedByUserId(src.getVerifiedByUserId());
        n.setVerifiedAt(src.getVerifiedAt());
        n.setDateOfBirth(src.getDateOfBirth());
        n.setIdDocumentType(src.getIdDocumentType());
        n.setIdDocumentNumber(src.getIdDocumentNumber());
        n.setIdDocumentCountry(src.getIdDocumentCountry());
        n.setBusinessNumber(src.getBusinessNumber());
        n.setCompanyNumber(src.getCompanyNumber());
        n.setIncorporationDate(src.getIncorporationDate());
        n.setRegisteredOffice(src.getRegisteredOffice());
        n.setTrustName(src.getTrustName());
        n.setSettlorName(src.getSettlorName());
        n.setExtraJson(src.getExtraJson());
        n.setJurisdictionCountry(src.getJurisdictionCountry());
        n.setCompanyHasConstitution(src.getCompanyHasConstitution());
        n.setNomineeStatus(src.getNomineeStatus());
        n.setCompanyComplexOwnership(src.getCompanyComplexOwnership());
        n.setCompanyPersonalAssets(src.getCompanyPersonalAssets());
        n.setCompanyNewDeveloper(src.getCompanyNewDeveloper());
        n.setTrustType(src.getTrustType());
        n.setTrustDiscretionary(src.getTrustDiscretionary());
        n.setTrustHoldingComplexity(src.getTrustHoldingComplexity());
        n.setSourceOfFunds(src.getSourceOfFunds());
    }

    /** The contact and background fields of a person record, onto a new one. */
    private static void copyPerson(BeneficialOwnerFields from, BeneficialOwner to) {
        if (from == null) return;
        to.setFullName(from.getFullName());
        to.setDateOfBirth(from.getDateOfBirth());
        to.setEmail(from.getEmail());
        to.setPhoneCountry(from.getPhoneCountry());
        to.setPhoneNumber(from.getPhoneNumber());
        to.setOccupation(from.getOccupation());
        to.setSourceOfFunds(from.getSourceOfFunds());
        to.setCountryOfResidence(from.getCountryOfResidence());
        to.setPhysicalAddress(from.getPhysicalAddress());
    }

    @Transactional
    public NodeDto updateNode(Long dealId, Long nodeId, UpdateNodeRequest req) {
        Deal deal = assertWritableOnEitherSide(dealId);
        OwnershipNode n = mustLoadNodeForDeal(deal, nodeId);
        StructureSide side = assertWritable(deal, n);
        // Compared by value rather than by what was sent: the form sends every field on every
        // save, so "present in the request" would clear a verification on any Update at all.
        List<Object> detailsBefore = detailsOf(n, personFor(n));
        if (req.nodeType() != null) {
            assertRetypeAllowed(n, req.nodeType());
            n.setNodeType(req.nodeType());
        }
        if (req.displayName() != null && !req.displayName().isBlank()) n.setDisplayName(req.displayName());
        if (req.dateOfBirth() != null) n.setDateOfBirth(req.dateOfBirth());
        if (req.idDocumentType() != null) n.setIdDocumentType(req.idDocumentType());
        if (req.idDocumentNumber() != null) n.setIdDocumentNumber(req.idDocumentNumber());
        if (req.idDocumentCountry() != null) n.setIdDocumentCountry(req.idDocumentCountry());
        if (req.businessNumber() != null) n.setBusinessNumber(req.businessNumber());
        if (req.companyNumber() != null) n.setCompanyNumber(req.companyNumber());
        if (req.incorporationDate() != null) n.setIncorporationDate(req.incorporationDate());
        if (req.registeredOffice() != null) n.setRegisteredOffice(req.registeredOffice());
        if (req.trustName() != null) n.setTrustName(req.trustName());
        if (req.trustDeedDocumentId() != null) n.setTrustDeedDocumentId(req.trustDeedDocumentId());
        if (req.settlorName() != null) n.setSettlorName(req.settlorName());
        if (req.extraJson() != null) n.setExtraJson(req.extraJson());
        // Null leaves them alone, like every other field here. An *empty* set is a value and
        // clears them — the same distinction applyPersonPatch draws between null and "".
        if (req.personRoles() != null) n.setPersonRoles(req.personRoles());
        if (req.reference() != null) n.setReference(req.reference());
        if (req.notes() != null) n.setNotes(req.notes());
        // Verification is not patchable from here. It carries a byline, and a byline the client
        // could write is no byline at all - see verifyNode.
        // Written unconditionally, and the one field here that breaks the leave-alone rule. A
        // percentage has to be clearable back to "not stated", and null is the only way a number
        // can say that — so an absent value has to mean erase, or emptying the field would report
        // success and change nothing, which is the silent no-op just fixed on the edge.
        //
        // The cost is that every caller must send it, including partial patches that care about
        // something else entirely. The one in-tree caller does, through buildNodePayload. A new
        // partial caller that forgets will clear it.
        n.setPropertyPercentage(normalisePercentage(req.propertyPercentage()));
        applyEntityFields(n, req.jurisdictionCountry(), req.companyHasConstitution(),
                req.nomineeStatus(), req.companyComplexOwnership(),
                req.companyPersonalAssets(), req.companyNewDeveloper(),
                req.trustType(), req.trustDiscretionary(), req.trustHoldingComplexity(),
                req.sourceOfFunds());

        BeneficialOwner person = personFor(n);
        if (req.person() != null && person != null) {
            // This write leaves the deal. The check is the person's own firm against this deal's,
            // deliberately not inherited from the deal-scoped URL the request arrived on.
            assertSameFirm(person, deal);
            applyPersonPatch(person, req.person());
            // display_name is NOT NULL and is what the tree renders, so it follows the name.
            if (person.getFullName() != null && !person.getFullName().isBlank()) {
                n.setDisplayName(person.getFullName());
            }
        }
        if (!detailsOf(n, person).equals(detailsBefore)) {
            verificationReset.clearIfVerified(n, "details changed");
        }
        // Screens again only if the name, date of birth or country of residence changed; the
        // service compares against what the owner was last screened as.
        pepChecks.onDetailsSaved(n, person);

        // Two of the company answers feed the deal's rating, so a node write is now one of the
        // ways it can move. Runs unconditionally: working out whether this particular patch
        // touched a risk-bearing field would be a second copy of the rule.
        recomputeRiskFor(deal, side);
        return NodeDto.from(n, person == null ? null : PersonDto.from(person),
                nameOf(n.getVerifiedByUserId()));
    }

    /**
     * Saves a new email address on the person behind an owner, and nothing else. Under the same rules
     * as an edit on the Details form, so a verification that vouched for the old address is cleared.
     *
     * <p>Not a partial {@link #updateNode}: that clears the share of the property when it is not sent.
     *
     * @return whether the address changed
     */
    @Transactional
    public boolean savePersonEmail(Long dealId, Long nodeId, String email) {
        Deal deal = assertWritableOnEitherSide(dealId);
        OwnershipNode n = mustLoadNodeForDeal(deal, nodeId);
        assertWritable(deal, n);
        BeneficialOwner person = personFor(n);
        if (person == null || Objects.equals(person.getEmail(), emptyToNull(email))) return false;
        assertSameFirm(person, deal);
        person.setEmail(emptyToNull(email));
        verificationReset.clearIfVerified(n, "details changed");
        return true;
    }

    /**
     * Grants a verification on one owner, or replaces the one it already has.
     *
     * <p>Its own verb rather than a field on the patch above, because the whole value of the
     * record is the byline, and the byline has to be written here: a caller that could name its
     * own verifier could name anyone. The client sends the decision; the server says who took it
     * and when.
     *
     * <p>Re-verifying overwrites all four columns. An owner cleared by exception and later
     * cleared outright is not two records - it is one owner whose latest decision stands, and the
     * superseded one lives in the audit trail where a history belongs.
     *
     * <p>No risk recompute. Nothing the score reads changes here; verification is evidence that
     * the answers are true, not one of the answers.
     */
    @Transactional
    public NodeDto verifyNode(Long dealId, Long nodeId, VerifyNodeRequest req) {
        Deal deal = assertWritableOnEitherSide(dealId);
        OwnershipNode n = mustLoadNodeForDeal(deal, nodeId);
        assertWritable(deal, n);

        NodeVerificationStatus outcome = req.outcome();
        if (!outcome.isVerified()) {
            // NOT_STARTED, IN_PROGRESS and FAILED are creation states. Letting this route write
            // one would give a reviewer a way to walk an owner backwards with a byline attached,
            // which reads as somebody having decided the owner is unverified.
            throw new BadRequestException("Verification outcome must be VERIFIED or VERIFIED_WITH_EXCEPTION");
        }

        boolean exception = outcome == NodeVerificationStatus.VERIFIED_WITH_EXCEPTION;
        String notes = req.notes() == null ? null : req.notes().trim();
        if (exception && (notes == null || notes.isEmpty())) {
            throw new BadRequestException("A reason is required when granting a verification exception");
        }

        n.setVerificationStatus(outcome);
        // Cleared on a plain verification. A note left over from a previous exception would sit
        // under a clean verification looking like its justification.
        n.setVerificationNotes(exception ? notes : null);
        n.setVerifiedByUserId(currentPrincipal().id());
        n.setVerifiedAt(Instant.now());

        BeneficialOwner person = personFor(n);
        return NodeDto.from(n, person == null ? null : PersonDto.from(person),
                nameOf(n.getVerifiedByUserId()));
    }

    /**
     * The display name behind a user id, or null.
     *
     * <p>Null for a user who has since gone: the columns carry no FK precisely so that a decision
     * outlives the account that took it, and the tab renders a missing name as no byline rather
     * than as an error.
     */
    private String nameOf(Long userId) {
        return userId == null ? null
                : users.findById(userId).map(User::getFullName).orElse(null);
    }

    /**
     * Removes a node and everything that was only held up by it.
     *
     * <p>"Everything under it" is not the same as "every descendant", because this is a graph and
     * not a tree: a person can be a shareholder in two subsidiaries. Deleting one of those
     * subsidiaries must leave the person in place, still owned by the other. So a descendant goes
     * only when nothing outside the deleted set still holds it — see {@link #doomedBy}.
     *
     * <p>This used to delete the target's own edges and stop, which left its children behind as
     * nodes with no parent. They did not disappear: they reappeared at the top of the tree under
     * "Not yet attached", so deleting a company scattered its owners rather than removing them.
     *
     * @return the ids actually removed, so the caller can record what went.
     */
    @Transactional
    public List<Long> deleteNode(Long dealId, Long nodeId, boolean force) {
        Deal deal = assertWritableOnEitherSide(dealId);
        OwnershipNode n = mustLoadNodeForDeal(deal, nodeId);
        StructureSide side = assertWritable(deal, n);

        List<OwnershipEdge> outgoing = edges.findAllByParentNodeId(n.getId());
        List<OwnershipEdge> incoming = edges.findAllByChildNodeId(n.getId());
        if (!force && (!outgoing.isEmpty() || !incoming.isEmpty())) {
            throw new BadRequestException(
                    "Node has " + outgoing.size() + " outgoing and " + incoming.size() +
                            " incoming edges. Pass ?force=true to cascade.");
        }

        Set<Long> doomed = doomedBy(n.getId());
        List<OwnershipNode> going = nodes.findAllById(doomed);

        // Before the rows go: the document table cascades off ownership_node in the database, so
        // once the nodes are gone there is nothing left to say which files belonged to them.
        stripDocuments(doomed);

        // The root may be any of them, not only the target.
        OwnershipStructure structure = structures.findById(n.getOwnershipStructureId()).orElse(null);
        if (structure != null && doomed.contains(structure.getRootNodeId())) {
            structure.setRootNodeId(null);
        }

        List<Long> personIds = going.stream()
                .map(OwnershipNode::getBeneficialOwnerId)
                .filter(Objects::nonNull)
                .toList();

        // ownership_edge cascades off both of its foreign keys (V6__ownership.sql), so every edge
        // between and into these nodes goes with them without any bookkeeping here.
        nodes.deleteAll(going);

        // Per removed node, not only the target: a cascaded individual left behind would still sit
        // on the deal's people list, pointing at a node that no longer exists.
        for (Long personId : personIds) removePersonIfHandAdded(deal, personId);

        // The deleted nodes may have been the only thing holding the deal at HIGH. Flushed first
        // so the recompute's own query cannot still see the rows, and run once for the whole
        // cascade rather than once per node.
        nodes.flush();
        recomputeRiskFor(deal, side);
        return List.copyOf(doomed);
    }

    /**
     * The node, plus every descendant that nothing outside the set still holds.
     *
     * <p>Collected as a subtree first, then shrunk: any candidate with a parent outside the set is
     * released, and releasing one can release its own descendants in turn, so it runs to a
     * fixpoint. A single pass would delete the children of a node it had just decided to keep.
     *
     * <p>Membership is decided on "still has a parent" rather than "still reachable from the root".
     * The root is nullable — {@code setRoot(null)} exists, and this method's own caller clears it —
     * and a detached subtree is a state the builder renders quite deliberately, so a reachability
     * rule would condemn nodes that are merely unattached.
     *
     * <p>One query per node per pass. Ownership structures run to a few dozen nodes at the outside,
     * so this stays clearer than the batched {@code findAllByParentNodeIdIn} equivalent.
     */
    private Set<Long> doomedBy(Long nodeId) {
        Set<Long> doomed = new LinkedHashSet<>();
        Deque<Long> frontier = new ArrayDeque<>();
        doomed.add(nodeId);
        frontier.add(nodeId);
        while (!frontier.isEmpty()) {
            for (OwnershipEdge edge : edges.findAllByParentNodeId(frontier.pollFirst())) {
                // The set doubles as the seen-set, which is what stops a diamond being walked twice
                // and a cycle spinning forever.
                if (doomed.add(edge.getChildNodeId())) frontier.add(edge.getChildNodeId());
            }
        }

        boolean released = true;
        while (released) {
            released = false;
            for (Long id : List.copyOf(doomed)) {
                if (id.equals(nodeId)) continue;          // the target goes whatever holds it
                boolean heldElsewhere = edges.findAllByChildNodeId(id).stream()
                        .anyMatch(e -> !doomed.contains(e.getParentNodeId()));
                if (heldElsewhere) {
                    doomed.remove(id);
                    released = true;
                }
            }
        }
        return doomed;
    }

    /**
     * Removes the stored files behind documents attached to nodes that are about to be deleted.
     *
     * <p>{@code document.ownership_node_id} is ON DELETE CASCADE, so Postgres hard-deletes those
     * rows by itself. What it cannot do is empty the bucket or write an audit entry, and without
     * this the files were stranded and their removal went unrecorded.
     *
     * <p>Not routed through {@code DocumentService.delete}, for two reasons. It would close a
     * constructor cycle through BeneficialOwnerService; and it is a <em>soft</em> delete, which is
     * the wrong operation for a row the database is about to remove outright — the only parts that
     * apply here are the object removal and the audit row.
     *
     * <p>The object stays while a past version refers to it, the same rule as
     * {@code DocumentService.delete}. A verified deal's version keeps its own copy of the
     * document row ({@code deal_version_document}) but shares the stored file, so removing it here
     * left every earlier sign-off listing evidence it could no longer produce (C-09). The row still
     * goes; only an unreferenced object is really removed.
     */
    private void stripDocuments(Set<Long> nodeIds) {
        for (Document doc : documents.findAllByOwnershipNodeIdIn(nodeIds)) {
            if (doc.getS3Key() != null && !versionDocuments.existsBySourceDocumentId(doc.getId())) {
                storage.delete(doc.getS3Key());
            }
            audit.record(AuditAction.DOCUMENT_DELETED, "Document", doc.getId(),
                    "Removed with ownership node " + doc.getOwnershipNodeId()
                            + ": " + doc.getOriginalFilename());
        }
    }

    /**
     * Removes the person behind a deleted node when nobody ever scanned an ID for them.
     *
     * <p>A hand-added individual exists only as that node, so leaving the person behind would
     * leave a name on the deal's people list that no longer appears anywhere in the structure.
     *
     * <p>A person who came from a scan is left alone: their evidence is still in the deal, and
     * removing them is {@code BeneficialOwnerService.removeIfOrphaned}'s job when the last image
     * of their card goes. The source document on the link is what tells the two apart.
     */
    private void removePersonIfHandAdded(Deal deal, Long personId) {
        DealBeneficialOwner link = ownerLinks.findAllByDealIdOrderByCreatedAtAsc(deal.getId()).stream()
                .filter(l -> l.getBeneficialOwnerId().equals(personId))
                .findFirst().orElse(null);
        if (link == null || link.getSourceDocumentId() != null) return;

        ownerLinks.delete(link);
        ownerLinks.flush();   // the count below must not see the row just removed
        if (ownerLinks.countByBeneficialOwnerId(personId) == 0) {
            owners.deleteById(personId);
        }
    }

    /* ---------- edge CRUD ---------- */

    @Transactional
    public EdgeDto createEdge(Long dealId, CreateEdgeRequest req) {
        Deal deal = assertWritableOnEitherSide(dealId);
        if (req.parentNodeId().equals(req.childNodeId())) {
            throw new BadRequestException("A node cannot be its own parent");
        }
        OwnershipNode parent = mustLoadNodeForDeal(deal, req.parentNodeId());
        OwnershipNode child = mustLoadNodeForDeal(deal, req.childNodeId());
        // Before the write gate: this is also what keeps a link from joining the vendor's
        // structure to the purchaser's, and the gate below is decided by the parent's side alone.
        if (!parent.getOwnershipStructureId().equals(child.getOwnershipStructureId())) {
            throw new BadRequestException("Parent and child belong to different ownership structures");
        }
        StructureSide side = assertWritable(deal, parent);
        if (parent.getNodeType().isLeafOnly()) {
            throw new BadRequestException(
                    "An individual cannot own another node — " + parent.getDisplayName()
                            + " is always the bottom of a chain");
        }

        edges.findByParentNodeIdAndChildNodeId(parent.getId(), child.getId())
                .ifPresent(existing -> {
                    throw new BadRequestException("Edge already exists between these nodes");
                });

        // Cycle check: if we can reach `parent` starting from `child`, adding this edge would close a cycle.
        if (canReach(child.getId(), parent.getId())) {
            throw new BadRequestException("Adding this edge would create a cycle");
        }

        // The child now has an owner above it, so it no longer holds the property directly and its
        // share of it goes. Enforced here rather than in the UI because that is the only place
        // every route in passes through: "Change owner" is composed client-side as create-then-
        // delete, so a check in the dialog would have to be repeated in the attach path and could
        // still be walked around by a caller hitting the API.
        //
        // Not restored on detach. A figure nobody re-entered after the move is not an answer
        // anybody gave, and the node comes back to the top of the chain blank.
        child.setPropertyPercentage(null);

        OwnershipEdge e = new OwnershipEdge();
        e.setParentNodeId(parent.getId());
        e.setChildNodeId(child.getId());
        e.setPercentage(normalisePercentage(req.percentage()));
        e.setRole(req.role());
        EdgeDto saved = EdgeDto.from(edges.save(e));
        // The child now sits under another entity, which changes what its answers count for —
        // a nested private company's nominee answer, for one.
        recomputeRiskFor(deal, side);
        return saved;
    }

    @Transactional
    public EdgeDto updateEdge(Long dealId, Long edgeId, UpdateEdgeRequest req) {
        Deal deal = assertWritableOnEitherSide(dealId);
        OwnershipEdge edge = edges.findById(edgeId)
                .orElseThrow(() -> new NotFoundException("Edge " + edgeId + " not found"));
        // Sanity: the edge's nodes must belong to this deal's structure.
        assertWritable(deal, mustLoadNodeForDeal(deal, edge.getParentNodeId()));
        // Written unconditionally, unlike the node patches: a percentage has to be clearable, and
        // the drawer already sends null for an emptied field. Reading null as "leave alone" here
        // made clearing one a silent no-op that still reported success. `role` keeps the
        // leave-alone rule — the form has no way to send it, so a null there means "not mentioned"
        // rather than "erase it".
        edge.setPercentage(normalisePercentage(req.percentage()));
        if (req.role() != null) edge.setRole(req.role());
        return EdgeDto.from(edge);
    }

    @Transactional
    public void deleteEdge(Long dealId, Long edgeId) {
        Deal deal = assertWritableOnEitherSide(dealId);
        OwnershipEdge edge = edges.findById(edgeId)
                .orElseThrow(() -> new NotFoundException("Edge " + edgeId + " not found"));
        StructureSide side = assertWritable(deal, mustLoadNodeForDeal(deal, edge.getParentNodeId()));
        edges.delete(edge);
        // The child may now sit directly on the property; see createEdge.
        recomputeRiskFor(deal, side);
    }

    /* ---------- sibling order ---------- */

    /**
     * Sets the order one owner’s children are drawn in, or the order of the top-level owners.
     *
     * <p>Position belongs to the LINK, not to the child: the structure is a graph, so a node owned
     * by two parents is drawn twice and its place under one owner says nothing about its place
     * under the other. Only a node at the top of the chain has no link to carry the answer, and
     * that is the one case where the node’s own column is read.
     *
     * <p>Written as a dense 0..n-1 over the whole sibling group in one transaction, which is why
     * the request has to name every sibling. Anything left out would keep whatever it had — most
     * often null, which sorts ahead of everything — and the caller would get an order it did not
     * ask for. Naming them all also catches a caller working from a tree that has gained a sibling
     * since it was loaded, instead of quietly rearranging around a row it cannot see.
     */
    @Transactional
    public TreeDto reorderSiblings(Long dealId, ReorderRequest req) {
        return reorderSiblings(dealId, null, req);
    }

    @Transactional
    public TreeDto reorderSiblings(Long dealId, StructureSide requestedSide, ReorderRequest req) {
        Deal deal = assertWritable(dealId, requestedSide);
        StructureSide side = sideOrSubject(deal, requestedSide);
        OwnershipStructure structure = structures.findByDealIdAndSide(deal.getId(), side)
                .orElseThrow(() -> new NotFoundException(
                        "Deal " + dealId + " has no ownership structure to reorder"));

        List<Long> wanted = req.childNodeIds();
        if (new HashSet<>(wanted).size() != wanted.size()) {
            throw new BadRequestException("The same node is listed twice in the new order");
        }

        if (req.parentNodeId() == null) {
            reorderTopLevel(structure, wanted);
        } else {
            reorderChildren(deal, structure, req.parentNodeId(), wanted);
        }
        return loadTree(structure);
    }

    /** The nodes with nothing above them, positioned on themselves for want of an edge. */
    private void reorderTopLevel(OwnershipStructure structure, List<Long> wanted) {
        List<OwnershipNode> all = nodes.findAllByOwnershipStructureIdOrderByIdAsc(structure.getId());
        List<Long> ids = all.stream().map(OwnershipNode::getId).toList();
        // Guarded like loadTree does: an IN over an empty list is not worth asking the database.
        Set<Long> owned = ids.isEmpty() ? Set.of() : edges.findAllByParentNodeIdIn(ids)
                .stream().map(OwnershipEdge::getChildNodeId).collect(java.util.stream.Collectors.toSet());
        Map<Long, OwnershipNode> byId = new LinkedHashMap<>();
        all.stream().filter(n -> !owned.contains(n.getId())).forEach(n -> byId.put(n.getId(), n));

        assertCoversExactly(byId.keySet(), wanted, "top-level owner");
        for (int i = 0; i < wanted.size(); i++) {
            byId.get(wanted.get(i)).setSortOrder(i);
        }
    }

    /** One owner’s children, positioned on the edges that hold them there. */
    private void reorderChildren(Deal deal, OwnershipStructure structure, Long parentNodeId, List<Long> wanted) {
        OwnershipNode parent = mustLoadNodeForDeal(deal, parentNodeId);
        // The gate was decided by the side the request named, so the parent must be on that side.
        assertOnStructure(parent, structure);
        Map<Long, OwnershipEdge> byChild = new LinkedHashMap<>();
        edges.findAllByParentNodeId(parent.getId())
                .forEach(e -> byChild.put(e.getChildNodeId(), e));

        assertCoversExactly(byChild.keySet(), wanted, "child of " + parent.getDisplayName());
        for (int i = 0; i < wanted.size(); i++) {
            byChild.get(wanted.get(i)).setSortOrder(i);
        }
    }

    /**
     * The new order must name the sibling group exactly — no strangers, nobody missed.
     *
     * <p>Both halves are reported by name rather than as one "does not match", because they mean
     * different things to whoever has to fix it: a stranger is a bad request, while a missing one
     * almost always means the caller’s copy of the tree is behind.
     */
    private void assertCoversExactly(Set<Long> actual, List<Long> wanted, String what) {
        List<Long> strangers = wanted.stream().filter(id -> !actual.contains(id)).toList();
        if (!strangers.isEmpty()) {
            throw new BadRequestException("Not a " + what + ": " + strangers);
        }
        List<Long> missing = actual.stream().filter(id -> !wanted.contains(id)).toList();
        if (!missing.isEmpty()) {
            throw new BadRequestException(
                    "The new order leaves out " + missing + " — reload the structure and try again");
        }
    }

    /* ---------- root ---------- */

    @Transactional
    public TreeDto setRoot(Long dealId, Long nodeId) {
        return setRoot(dealId, null, nodeId);
    }

    @Transactional
    public TreeDto setRoot(Long dealId, StructureSide requestedSide, Long nodeId) {
        Deal deal = assertWritable(dealId, requestedSide);
        StructureSide side = sideOrSubject(deal, requestedSide);
        OwnershipStructure structure = structures.findByDealIdAndSide(deal.getId(), side)
                .orElseGet(() -> createEmptyStructure(deal.getId(), side));
        if (nodeId == null) {
            structure.setRootNodeId(null);
        } else {
            OwnershipNode n = mustLoadNodeForDeal(deal, nodeId);
            assertOnStructure(n, structure);
            structure.setRootNodeId(n.getId());
        }
        return loadTree(structure);
    }

    /* ---------- extraction-driven creation ---------- */

    /**
     * Creates the INDIVIDUAL node for a person read off a scanned ID.
     *
     * <p><strong>No permission check, deliberately.</strong> Every other entry point on this
     * service runs {@code assertReadable}, which reads the caller from the SecurityContext. The
     * OCR worker runs on a scheduler thread and has no SecurityContext, so that call would throw
     * rather than deny. Authorisation for this write already happened upstream: the broker had to
     * pass {@code mustLoadDealForWrite} to upload the document this person came from. Do not call
     * this from a controller.
     *
     * <p>The node is created as an <em>unattached leaf</em> — no ownership_edge rows. The entity
     * that actually owns the property (company, trust, partnership) is not established until the
     * compliance review, so there is no parent to attach to and inventing one would fabricate a
     * structure nobody asserted.
     */
    @Transactional
    public OwnershipNode attachExtractedIndividual(Long dealId,
                                                   Long beneficialOwnerId,
                                                   String displayName,
                                                   LocalDate dateOfBirth,
                                                   String idDocumentType) {
        OwnershipStructure structure = subjectStructureOf(dealId);

        OwnershipNode n = new OwnershipNode();
        n.setOwnershipStructureId(structure.getId());
        n.setNodeType(NodeType.INDIVIDUAL);
        n.setDisplayName(displayName);
        n.setDateOfBirth(dateOfBirth);
        n.setIdDocumentType(idDocumentType);
        n.setBeneficialOwnerId(beneficialOwnerId);
        n.setVerificationStatus(NodeVerificationStatus.NOT_STARTED);
        return nodes.save(n);
    }

    /* ---------- answer-driven creation ---------- */

    /** The name a trust carries until someone tells us what it is actually called. */
    public static final String UNNAMED_TRUST = "NAME NOT PROVIDED";

    /**
     * Creates the TRUST node implied by a deal answering "yes, a trust is involved".
     *
     * <p><strong>No permission check, deliberately</strong> — the same reasoning as
     * {@link #attachExtractedIndividual}. The answer that triggers this is usually the broker's,
     * given in the create form, and {@code createNode} is gated to compliance officers and senior
     * managers. Routing an agent's answer through it would fail; widening that endpoint so it
     * would not is a far larger grant than this needs. The caller has already passed
     * {@code mustFindEditable} on the deal. Do not call this from a controller.
     *
     * <p>Named rather than left blank because {@code display_name} is NOT NULL — and a name that
     * says what is missing asks the next reader for exactly the thing that is missing, which
     * "Unknown" would not.
     *
     * <p>Roots itself only on an empty structure, where a trust that owns the property is the
     * likeliest reading and there is nothing to displace. Otherwise it stands detached and the
     * reviewer attaches it, the same state a scanned ID lands in and one the tree already has a
     * band for.
     *
     * @return the node created, or {@code null} if this deal already has a trust on it
     */
    @Transactional
    public OwnershipNode attachImpliedTrust(Long dealId) {
        OwnershipStructure structure = subjectStructureOf(dealId);

        List<OwnershipNode> existing = nodes.findAllByOwnershipStructureIdOrderByIdAsc(structure.getId());
        // Belt and braces with the caller's transition check: that one stops the repeat saves the
        // create form makes on every section move, this one stops everything else.
        if (existing.stream().anyMatch(n -> n.getNodeType() == NodeType.TRUST)) return null;

        OwnershipNode n = new OwnershipNode();
        n.setOwnershipStructureId(structure.getId());
        n.setNodeType(NodeType.TRUST);
        n.setDisplayName(UNNAMED_TRUST);
        n.setVerificationStatus(NodeVerificationStatus.NOT_STARTED);
        OwnershipNode saved = nodes.save(n);

        if (existing.isEmpty()) structure.setRootNodeId(saved.getId());
        return saved;
    }

    /**
     * Updates the node standing for a person once extraction has read their card.
     *
     * <p>Same no-permission-check reasoning as {@link #attachExtractedIndividual}: the caller is
     * the OCR worker, on a scheduler thread with no SecurityContext.
     *
     * <p>A no-op when the node has since been removed — a broker can delete the scan while
     * extraction is still in flight.
     */
    @Transactional
    public void refreshExtractedIndividual(Long beneficialOwnerId, String displayName, LocalDate dateOfBirth) {
        nodes.findFirstByBeneficialOwnerId(beneficialOwnerId).ifPresent(n -> {
            if (displayName != null) n.setDisplayName(displayName);
            if (dateOfBirth != null) n.setDateOfBirth(dateOfBirth);
            // A scan can complete the details a screen needs, or change them.
            pepChecks.onDetailsSaved(n, personFor(n));
        });
    }

    /**
     * Records what kind of ID a person's scan turned out to be, and its number, on their node.
     *
     * <p>Same no-permission-check reasoning as {@link #refreshExtractedIndividual}.
     *
     * <p>The type is written only over a blank or {@code UNKNOWN_ID}, so a type a reviewer set
     * by hand stands. The number fills a blank, and replaces an existing one only when the caller
     * says the new reading is strictly more confident than the last OCR one.
     *
     * @return whether the number was written
     */
    @Transactional
    public boolean recordExtractedIdDocument(Long beneficialOwnerId, String idDocumentType,
                                             String idDocumentNumber, boolean replaceNumber) {
        return nodes.findFirstByBeneficialOwnerId(beneficialOwnerId).map(n -> {
            String currentType = n.getIdDocumentType();
            if (idDocumentType != null
                    && (currentType == null || DocumentType.UNKNOWN_ID.name().equals(currentType))) {
                n.setIdDocumentType(idDocumentType);
            }
            if (idDocumentNumber == null) return false;
            String currentNumber = n.getIdDocumentNumber();
            if (currentNumber == null || currentNumber.isBlank() || replaceNumber) {
                n.setIdDocumentNumber(idDocumentNumber);
                return true;
            }
            return false;
        }).orElse(false);
    }

    /**
     * Whether a reviewer has already cleared the node standing for this person. Extraction must not
     * change identity a reviewer has signed their name to (C-13). Same lookup as
     * {@link #refreshExtractedIndividual}, so it answers for the node that method would write.
     */
    @Transactional(readOnly = true)
    public boolean isVerifiedIndividual(Long beneficialOwnerId) {
        return nodes.findFirstByBeneficialOwnerId(beneficialOwnerId)
                .map(n -> n.getVerificationStatus() != null && n.getVerificationStatus().isVerified())
                .orElse(false);
    }

    /**
     * The people behind the counterparty's individuals on a deal - the purchaser's on a sale, the
     * vendor's on a purchase.
     *
     * <p>They are linked to the deal like everyone else (the link is what removal and the upload
     * check go by), so readers of the deal's people that mean the client's - the people list, the
     * versions - take these out. No permission check: a read for callers that have run their own.
     */
    @Transactional(readOnly = true)
    public Set<Long> counterpartyPersonIds(Long dealId) {
        Deal deal = deals.findById(dealId).orElse(null);
        if (deal == null) return Set.of();
        return structures.findCounterpartyOf(deal)
                .map(s -> nodes.findAllByOwnershipStructureIdOrderByIdAsc(s.getId()).stream()
                        .map(OwnershipNode::getBeneficialOwnerId)
                        .filter(Objects::nonNull)
                        .collect(java.util.stream.Collectors.toSet()))
                .orElse(Set.of());
    }

    /** Removes the node standing for a person. Used when their last scan is deleted. */
    @Transactional
    public void removeExtractedIndividual(Long beneficialOwnerId) {
        nodes.findFirstByBeneficialOwnerId(beneficialOwnerId).ifPresent(nodes::delete);
    }

    /* ---------- helpers ---------- */

    /** The side a caller named, or the client's when it named none. */
    private static StructureSide sideOrSubject(Deal deal, StructureSide side) {
        return side != null ? side : StructureSide.subjectOf(deal.getTransactionType());
    }

    /** The client's structure, created if the deal has none yet. */
    private OwnershipStructure subjectStructureOf(Long dealId) {
        Deal deal = deals.findById(dealId)
                .orElseThrow(() -> new NotFoundException("Deal " + dealId + " not found"));
        return structures.findSubjectOf(deal)
                .orElseGet(() -> createEmptyStructure(dealId,
                        StructureSide.subjectOf(deal.getTransactionType())));
    }

    private OwnershipStructure createEmptyStructure(Long dealId, StructureSide side) {
        OwnershipStructure s = new OwnershipStructure();
        s.setDealId(dealId);
        s.setSide(side);
        return structures.save(s);
    }

    /**
     * Only the client's owners feed the deal's rating. A counterparty write on a CLOSED deal has
     * nothing to say to it, and recomputing there would only risk restamping a signed-off rating.
     */
    private void recomputeRiskFor(Deal deal, StructureSide side) {
        if (side == StructureSide.subjectOf(deal.getTransactionType())) risk.recomputeFor(deal.getId());
    }

    private TreeDto loadTree(OwnershipStructure structure) {
        List<OwnershipNode> nodeList = nodes.findAllByOwnershipStructureIdOrderByIdAsc(structure.getId());
        List<Long> nodeIds = nodeList.stream().map(OwnershipNode::getId).toList();
        List<OwnershipEdge> edgeList = nodeIds.isEmpty()
                ? List.of()
                : edges.findAllByParentNodeIdIn(nodeIds);

        // One query for every person on the tree, rather than one per individual node.
        List<Long> ownerIds = nodeList.stream()
                .map(OwnershipNode::getBeneficialOwnerId)
                .filter(java.util.Objects::nonNull)
                .toList();
        Map<Long, PersonDto> people = new HashMap<>();
        if (!ownerIds.isEmpty()) {
            owners.findAllById(ownerIds).forEach(o -> people.put(o.getId(), PersonDto.from(o)));
        }

        // And one query for every verifier on the tree. Resolving a name per node would be an
        // N+1 across the whole structure to render a caption.
        List<Long> verifierIds = nodeList.stream()
                .map(OwnershipNode::getVerifiedByUserId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, String> verifierNames = new HashMap<>();
        if (!verifierIds.isEmpty()) {
            users.findAllById(verifierIds).forEach(u -> verifierNames.put(u.getId(), u.getFullName()));
        }

        return new TreeDto(
                structure.getId(),
                structure.getDealId(),
                structure.getRootNodeId(),
                structure.getNotes(),
                nodeList.stream()
                        .map(n -> NodeDto.from(n, people.get(n.getBeneficialOwnerId()),
                                verifierNames.get(n.getVerifiedByUserId())))
                        .toList(),
                edgeList.stream().map(EdgeDto::from).toList());
    }

    /* ---------- the person behind an individual ---------- */

    /**
     * Creates the firm-scoped person record for a hand-added individual, and links them to the
     * deal so they appear alongside the people read off scanned IDs.
     *
     * <p>The mirror of {@code BeneficialOwnerService.createProvisional}, which does the same for
     * an individual arriving through an upload. Both paths end with one node, one person and one
     * deal link; only the trigger differs.
     */
    private BeneficialOwner createPersonFor(Deal deal, String displayName) {
        Long firmId = firmIdFor(deal);
        if (firmId == null) {
            throw new NotFoundException("Branch for deal " + deal.getId() + " not found");
        }
        BeneficialOwner person = new BeneficialOwner();
        person.setRealEstateFirmId(firmId);
        person.setFullName(displayName);
        person = owners.save(person);
        ownerLinks.save(new DealBeneficialOwner(deal.getId(), person.getId(), null));
        return person;
    }

    private BeneficialOwner personFor(OwnershipNodeFields n) {
        return n.getBeneficialOwnerId() == null
                ? null
                : owners.findById(n.getBeneficialOwnerId()).orElse(null);
    }

    /** Only non-null fields are written; an empty string is a value and clears the field. */
    /**
     * Everything about an owner a verification vouches for — what the Details form edits, the
     * person record behind an individual included.
     *
     * <p>Left out on purpose: the roles (the form's Type), the share of the property and the sort
     * order, which say where the owner sits rather than who they are, and the verification itself.
     */
    private static List<Object> detailsOf(OwnershipNodeFields n, BeneficialOwner p) {
        return java.util.Arrays.asList(
                n.getNodeType(), n.getDisplayName(), n.getDateOfBirth(),
                n.getIdDocumentType(), n.getIdDocumentNumber(), n.getIdDocumentCountry(),
                n.getBusinessNumber(), n.getCompanyNumber(), n.getIncorporationDate(),
                n.getRegisteredOffice(), n.getTrustName(), n.getTrustDeedDocumentId(),
                n.getSettlorName(), n.getExtraJson(), n.getReference(), n.getNotes(),
                n.getJurisdictionCountry(), n.getCompanyHasConstitution(), n.getNomineeStatus(),
                n.getCompanyComplexOwnership(), n.getCompanyPersonalAssets(), n.getCompanyNewDeveloper(),
                n.getTrustType(), n.getTrustDiscretionary(), n.getTrustHoldingComplexity(),
                n.getSourceOfFunds(),
                p == null ? null : p.getFullName(),
                p == null ? null : p.getEmail(),
                p == null ? null : p.getPhoneCountry(),
                p == null ? null : p.getPhoneNumber(),
                p == null ? null : p.getOccupation(),
                p == null ? null : p.getSourceOfFunds(),
                p == null ? null : p.getCountryOfResidence(),
                p == null ? null : p.getPhysicalAddress());
    }

    private static void applyPersonPatch(BeneficialOwner person, PersonPatch patch) {
        if (patch == null) return;
        if (patch.fullName() != null && !patch.fullName().isBlank()) person.setFullName(patch.fullName().trim());
        if (patch.email() != null) person.setEmail(emptyToNull(patch.email()));
        if (patch.phoneCountry() != null) person.setPhoneCountry(emptyToNull(patch.phoneCountry()));
        if (patch.phoneNumber() != null) person.setPhoneNumber(emptyToNull(patch.phoneNumber()));
        if (patch.occupation() != null) person.setOccupation(emptyToNull(patch.occupation()));
        if (patch.sourceOfFunds() != null) person.setSourceOfFunds(emptyToNull(patch.sourceOfFunds()));
        if (patch.countryOfResidence() != null) {
            person.setCountryOfResidence(emptyToNull(patch.countryOfResidence()));
        }
        if (patch.physicalAddress() != null) {
            person.setPhysicalAddress(emptyToNull(patch.physicalAddress()));
        }
    }

    private static String emptyToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    private void assertSameFirm(BeneficialOwner person, Deal deal) {
        if (!person.getRealEstateFirmId().equals(firmIdFor(deal))) {
            throw new ForbiddenException("That person belongs to another reporting entity");
        }
    }

    /**
     * A node with children cannot become an individual, for the same reason an individual cannot
     * be given children: the type says it owns nothing.
     */
    private void assertRetypeAllowed(OwnershipNode n, NodeType next) {
        if (next.isLeafOnly() && !edges.findAllByParentNodeId(n.getId()).isEmpty()) {
            throw new BadRequestException(
                    "\"" + n.getDisplayName() + "\" owns other nodes, so it cannot become an individual."
                            + " Detach them first.");
        }
    }

    private void inheritIdentity(Deal deal, OwnershipNode target, Long sourceNodeId) {
        OwnershipNode source = nodes.findById(sourceNodeId)
                .orElseThrow(() -> new NotFoundException("Node " + sourceNodeId + " not found"));
        OwnershipStructure sourceStructure = structures.findById(source.getOwnershipStructureId())
                .orElseThrow(() -> new NotFoundException("Structure for node " + sourceNodeId + " not found"));
        Deal sourceDeal = assertReadable(sourceStructure.getDealId());
        if (Objects.equals(firmIdFor(sourceDeal), firmIdFor(deal))) {
            target.setIdentityKey(source.getIdentityKey());
        }
    }

    /* ---------- documents that follow a person onto a new deal ---------- */

    /**
     * Copies every document filed against {@code sourceNodeId} onto {@code target}, each as its own
     * new object in the bucket.
     *
     * <p><strong>Why not simply point a second row at the same key.</strong> Nothing here counts
     * references: {@link #stripDocuments} and {@code DocumentService.delete} both call
     * {@code storage.delete} the moment their row goes, so a shared key means whichever deal is
     * tidied first destroys the other one's evidence and leaves behind an ACTIVE row whose download
     * 404s. Two objects cost bytes; one object costs a file nobody can explain the loss of.
     *
     * <p>Done here rather than through {@code DocumentService} because that service reaches
     * {@code BeneficialOwnerService}, which reaches this one — the same constructor cycle that put
     * {@link #stripDocuments} in this class.
     */
    private Map<Long, Long> copyDocumentsOnto(Deal deal, OwnershipNode target, Long sourceNodeId) {
        OwnershipNode source = nodes.findById(sourceNodeId)
                .orElseThrow(() -> new NotFoundException("Node " + sourceNodeId + " not found"));
        OwnershipStructure sourceStructure = structures.findById(source.getOwnershipStructureId())
                .orElseThrow(() -> new NotFoundException("Structure for node " + sourceNodeId + " not found"));
        // The URL this request arrived on speaks for the deal being added to, not the one being
        // read from. Without this a caller could lift documents off any deal by guessing node ids.
        Deal sourceDeal = assertReadable(sourceStructure.getDealId());

        return copyDocuments(documentsOn(source), sourceDeal, null, deal, target);
    }

    /**
     * Copies already-authorised documents, live or as a past version listed them. A version's files
     * are still in the bucket after the live document is deleted: every delete keeps an object a
     * version refers to.
     *
     * @return each source document's id against its copy's, so a reference to one can follow
     */
    private Map<Long, Long> copyDocuments(List<? extends DocumentFields> sources, Deal sourceDeal,
                                          Integer sourceVersionNo, Deal deal, OwnershipNode target) {
        Map<Long, Long> copied = new HashMap<>();
        if (sources.isEmpty()) return copied;

        // Keys already written, for the sweep below. The transaction can undo the rows; only this
        // can undo the objects.
        List<String> written = new ArrayList<>();
        try {
            for (DocumentFields src : sources) {
                String key = buildDocumentKey(deal.getId(), target.getId(), src.getOriginalFilename());
                // Object first, row second — the same order confirmUpload guarantees, so an ACTIVE
                // row never promises bytes that are not there.
                storage.copy(src.getS3Key(), key);
                written.add(key);
                copied.put(src.getDocumentId(), documents.save(copyOf(src, deal, target, key)).getId());
                audit.record(AuditAction.DOCUMENT_UPLOADED, "Document", src.getDocumentId(),
                        "Copied " + src.getOriginalFilename() + " from deal " + sourceDeal.getId()
                                + (sourceVersionNo == null ? "" : " version " + sourceVersionNo)
                                + " onto node " + target.getId());
            }
        } catch (RuntimeException e) {
            // The transaction rolls the rows back; the bucket has no transaction, so anything
            // already copied would sit there unreferenced forever.
            for (String key : written) storage.delete(key);
            throw e;
        }
        return copied;
    }

    /**
     * What the node's Documents tab shows: files filed against the node, plus the identity scans
     * hanging off the person behind it.
     *
     * <p>Both halves are needed. A scanned ID has a {@code beneficialOwnerId} and a null
     * {@code ownershipNodeId}, so looking only at the node would miss exactly the passport that
     * justifies the verification status travelling with it. Mirrors
     * {@code DocumentService.listForNode}.
     */
    private List<Document> documentsOn(OwnershipNodeFields node) {
        Map<Long, Document> byId = new LinkedHashMap<>();
        for (Document d : documents.findAllByOwnershipNodeIdAndStatusOrderByCreatedAtDesc(
                node.getNodeId(), DocumentStatus.ACTIVE)) {
            byId.put(d.getId(), d);
        }
        if (node.getBeneficialOwnerId() != null) {
            for (Document d : documents.findAllByBeneficialOwnerIdAndStatus(
                    node.getBeneficialOwnerId(), DocumentStatus.ACTIVE)) {
                byId.putIfAbsent(d.getId(), d);
            }
        }
        return List.copyOf(byId.values());
    }

    /**
     * The copy, shaped exactly like a document uploaded on the target node's own Documents tab.
     *
     * <p>Two fields carry the whole safety story, and they pull in opposite directions:
     * <ul>
     *   <li>{@code ownershipNodeId} is <em>set</em>, or {@link #stripDocuments} — which finds
     *       documents only by node — would never see this row again, stranding its object in the
     *       bucket when the node is deleted.</li>
     *   <li>{@code beneficialOwnerId} is <em>left null</em>, which is what a node-filed upload does
     *       anyway. {@code BeneficialOwnerService.removeIfOrphaned} runs after every document
     *       delete: for a person a deal-form scan created (the link carries a
     *       {@code sourceDocumentId}), it asks whether any ACTIVE document still names them and
     *       hard-deletes their node if none does. Naming the person here would mean a reviewer
     *       deleting the last copied file silently deleted the owner they were looking at.</li>
     * </ul>
     *
     * <p>The extraction is copied but never re-run. It was read off these exact bytes, and Textract
     * is billed by the page; the OCR queue only claims PENDING rows, so a DONE copy is invisible to
     * it, as is anything filed against a node.
     */
    private Document copyOf(DocumentFields src, Deal deal, OwnershipNode target, String key) {
        Document d = new Document();
        d.setS3Key(key);
        d.setOriginalFilename(src.getOriginalFilename());
        d.setContentType(src.getContentType());
        d.setSizeBytes(src.getSizeBytes());
        d.setDocumentType(src.getDocumentType());
        d.setStatus(DocumentStatus.ACTIVE);
        d.setDealId(deal.getId());
        d.setOwnershipNodeId(target.getId());
        d.setBeneficialOwnerId(null);
        d.setIdSide(src.getIdSide());
        d.setUploadedByUserId(currentPrincipal().id());

        boolean extracted = src.getOcrStatus() == OcrStatus.DONE;
        d.setOcrStatus(extracted ? OcrStatus.DONE : OcrStatus.NOT_APPLICABLE);
        if (extracted) {
            d.setOcrProvider(src.getOcrProvider());
            d.setOcrRawText(src.getOcrRawText());
            d.setOcrFields(src.getOcrFields());
            d.setOcrConfidence(src.getOcrConfidence());
            d.setOcrCompletedAt(src.getOcrCompletedAt());
        }
        // Queue bookkeeping belongs to the row that was actually queued. Left at its defaults, this
        // copy can never be claimed, retried, or counted as a failed attempt.
        d.setOcrAttemptCount(0);
        return d;
    }

    /** Mirrors {@code DocumentService.buildKey}: same layout, so copies file where uploads do. */
    private static String buildDocumentKey(Long dealId, Long nodeId, String filename) {
        String sanitised = filename == null ? "file"
                : filename.replaceAll("[^A-Za-z0-9._-]", "_");
        return "deals/" + dealId + "/nodes/" + nodeId + "/" + UUID.randomUUID() + "-" + sanitised;
    }

    private Deal assertReadable(Long dealId) {
        Deal deal = deals.findById(dealId)
                .orElseThrow(() -> new NotFoundException("Deal " + dealId + " not found"));
        lifecycle.assertCanRead(deal, currentPrincipal(), firmIdFor(deal));
        return deal;
    }

    /**
     * The gate for every change to a structure: the same rule as editing the deal itself, so a
     * VERIFIED or CLOSED deal's owners cannot move under its sign-off without a reopen or
     * revert on the record (C-15). Read scope alone used to be enough.
     *
     * <p>ROOT keeps read scope, as in {@code DocumentService.delete}: it belongs to no firm, so the
     * firm check inside assertEditable could never pass. It reaches only the two delete endpoints.
     *
     * <p>The counterparty's side answers to its own status rule instead
     * ({@link DealLifecycleService#assertCounterpartyEditable}): open once the deal has closed as
     * completed, which is exactly when the client's side is shut.
     */
    private Deal assertWritable(Long dealId, StructureSide side) {
        Deal deal = deals.findById(dealId)
                .orElseThrow(() -> new NotFoundException("Deal " + dealId + " not found"));
        assertWritable(deal, side);
        return deal;
    }

    private void assertWritable(Deal deal, StructureSide side) {
        side = sideOrSubject(deal, side);
        UserPrincipal actor = currentPrincipal();
        if (actor.role() == nz.amldock.user.Role.ROOT) {
            // ROOT skips assertEditable (it belongs to no firm) but not the branch's hold.
            lifecycle.assertCanRead(deal, actor, firmIdFor(deal));
            lifecycle.assertBranchWritable(deal);
            return;
        }
        if (side == StructureSide.counterpartyOf(deal.getTransactionType())) {
            lifecycle.assertCounterpartyEditable(deal, actor, firmIdFor(deal));
        } else {
            lifecycle.assertEditable(deal, actor, firmIdFor(deal));
        }
    }

    /**
     * The first half of the gate for a change to an existing node or edge, run before the node is
     * looked up: could this actor write to <em>either</em> side of this deal now? Which side the
     * node is on is not known yet, and a deal that is locked on both should say so before it says
     * anything about the ids in the request.
     *
     * <p>Answered with the counterparty's rule while that side is open, the client's otherwise — so a
     * locked deal still reads "cannot be edited". {@link #assertWritable(Deal, OwnershipNode)} then
     * decides by the node's own side.
     */
    private Deal assertWritableOnEitherSide(Long dealId) {
        Deal deal = deals.findById(dealId)
                .orElseThrow(() -> new NotFoundException("Deal " + dealId + " not found"));
        assertWritable(deal, DealLifecycleService.canEditCounterparty(deal.getStatus(), deal.getPropertySold())
                ? StructureSide.counterpartyOf(deal.getTransactionType())
                : StructureSide.subjectOf(deal.getTransactionType()));
        return deal;
    }

    /**
     * The write gate for a change to an existing node, decided by the side the node is on rather
     * than by anything the caller says — so neither side can be edited under the other's rule.
     * Always after {@link #assertWritableOnEitherSide}.
     *
     * @return that side, for the caller's risk recompute.
     */
    private StructureSide assertWritable(Deal deal, OwnershipNode node) {
        StructureSide side = sideOf(node);
        // ROOT's gate is the same on both sides, and assertWritableOnEitherSide has already run it.
        if (currentPrincipal().role() != nz.amldock.user.Role.ROOT) {
            assertWritable(deal, side);
        }
        return side;
    }

    private StructureSide sideOf(OwnershipNode node) {
        return structures.findById(node.getOwnershipStructureId())
                .map(OwnershipStructure::getSide)
                .orElseThrow(() -> new NotFoundException("Structure for node " + node.getId() + " not found"));
    }

    /** A node named in a request scoped to one side must stand on that side's structure. */
    private static void assertOnStructure(OwnershipNode node, OwnershipStructure structure) {
        if (!node.getOwnershipStructureId().equals(structure.getId())) {
            throw new BadRequestException("Node " + node.getId() + " is not on the "
                    + structure.getSide().name().toLowerCase() + "'s structure");
        }
    }

    private Long firmIdFor(Deal deal) {
        return branches.findById(deal.getFirmBranchId())
                .map(FirmBranch::getRealEstateFirmId).orElse(null);
    }

    /** Loads a node and ensures it belongs to the given deal's structure. */
    private OwnershipNode mustLoadNodeForDeal(Deal deal, Long nodeId) {
        OwnershipNode n = nodes.findById(nodeId)
                .orElseThrow(() -> new NotFoundException("Node " + nodeId + " not found"));
        OwnershipStructure structure = structures.findById(n.getOwnershipStructureId())
                .orElseThrow(() -> new NotFoundException("Structure for node " + nodeId + " not found"));
        if (!structure.getDealId().equals(deal.getId())) {
            throw new BadRequestException("Node " + nodeId + " does not belong to deal " + deal.getId());
        }
        return n;
    }

    /** BFS from `start`. Returns true if `target` is reachable following parent→child edges. */
    private boolean canReach(Long start, Long target) {
        if (start.equals(target)) return true;
        Deque<Long> frontier = new ArrayDeque<>();
        Set<Long> seen = new HashSet<>();
        frontier.add(start);
        seen.add(start);
        while (!frontier.isEmpty()) {
            Long current = frontier.pollFirst();
            for (OwnershipEdge edge : edges.findAllByParentNodeId(current)) {
                Long child = edge.getChildNodeId();
                if (child.equals(target)) return true;
                if (seen.add(child)) frontier.add(child);
            }
        }
        return false;
    }

    private static BigDecimal normalisePercentage(BigDecimal v) {
        if (v == null) return null;
        if (v.signum() < 0 || v.compareTo(new BigDecimal("100")) > 0) {
            throw new BadRequestException("Percentage must be between 0 and 100");
        }
        return v.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private void applyNodeFields(OwnershipNode n,
                                 java.time.LocalDate dob, String idType, String idNumber, String idCountry,
                                 String businessNumber, String companyNumber,
                                 java.time.LocalDate incorpDate, String regOffice,
                                 String trustName, Long trustDeedDocId, String settlorName,
                                 String extraJson) {
        if (dob != null) n.setDateOfBirth(dob);
        if (idType != null) n.setIdDocumentType(idType);
        if (idNumber != null) n.setIdDocumentNumber(idNumber);
        if (idCountry != null) n.setIdDocumentCountry(idCountry);
        if (businessNumber != null) n.setBusinessNumber(businessNumber);
        if (companyNumber != null) n.setCompanyNumber(companyNumber);
        if (incorpDate != null) n.setIncorporationDate(incorpDate);
        if (regOffice != null) n.setRegisteredOffice(regOffice);
        if (trustName != null) n.setTrustName(trustName);
        if (trustDeedDocId != null) n.setTrustDeedDocumentId(trustDeedDocId);
        if (settlorName != null) n.setSettlorName(settlorName);
        if (extraJson != null) n.setExtraJson(extraJson);
    }

    /**
     * Every entity-type field, applied the same way the rest of the patch is: only non-null
     * values are written.
     *
     * <p>Not gated on the node type. Which fields a type shows is the form's business, and
     * repeating that rule here would be a second copy of it, free to disagree with the first.
     */
    private static void applyEntityFields(OwnershipNode n,
                                          String jurisdictionCountry, Boolean hasConstitution,
                                          NomineeStatus nominee, Boolean complexOwnership,
                                          Boolean personalAssets, Boolean newDeveloper,
                                          TrustType trustType, Boolean discretionary,
                                          TrustHoldingComplexity holdingComplexity,
                                          String sourceOfFunds) {
        if (jurisdictionCountry != null) n.setJurisdictionCountry(emptyToNull(jurisdictionCountry));
        if (hasConstitution != null) n.setCompanyHasConstitution(hasConstitution);
        if (nominee != null) n.setNomineeStatus(nominee);
        if (complexOwnership != null) n.setCompanyComplexOwnership(complexOwnership);
        if (personalAssets != null) n.setCompanyPersonalAssets(personalAssets);
        if (newDeveloper != null) n.setCompanyNewDeveloper(newDeveloper);
        if (trustType != null) n.setTrustType(trustType);
        if (discretionary != null) n.setTrustDiscretionary(discretionary);
        if (holdingComplexity != null) n.setTrustHoldingComplexity(holdingComplexity);
        if (sourceOfFunds != null) n.setSourceOfFunds(emptyToNull(sourceOfFunds));
    }

    private UserPrincipal currentPrincipal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal up) return up;
        throw new BadRequestException("No authenticated user");
    }
}
