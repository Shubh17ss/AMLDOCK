package nz.amldock.individual;

import nz.amldock.beneficialowner.BeneficialOwner;
import nz.amldock.beneficialowner.BeneficialOwnerFields;
import nz.amldock.beneficialowner.BeneficialOwnerRepository;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.deal.Deal;
import nz.amldock.common.web.IdPage;
import nz.amldock.common.web.PageRequests;
import nz.amldock.common.web.PageResponse;
import nz.amldock.deal.DealListService;
import nz.amldock.deal.DealRepository;
import nz.amldock.deal.DealScope;
import nz.amldock.deal.DealService;
import nz.amldock.deal.dto.DealDto;
import nz.amldock.deal.version.DealVersion;
import nz.amldock.deal.version.DealVersionNode;
import nz.amldock.deal.version.DealVersionNodeRepository;
import nz.amldock.deal.version.DealVersionPepCheck;
import nz.amldock.deal.version.DealVersionPepCheckRepository;
import nz.amldock.deal.version.DealVersionOwnerReader;
import nz.amldock.deal.version.DealVersionPerson;
import nz.amldock.deal.version.DealVersionPersonRepository;
import nz.amldock.deal.version.DealVersionRepository;
import nz.amldock.document.DocumentService;
import nz.amldock.document.dto.DocumentDto;
import nz.amldock.ownership.NodeType;
import nz.amldock.ownership.OwnershipNode;
import nz.amldock.ownership.OwnershipNodeFields;
import nz.amldock.ownership.OwnershipNodeRepository;
import nz.amldock.ownership.OwnershipStructure;
import nz.amldock.ownership.OwnershipStructureRepository;
import nz.amldock.ownership.OwnershipSubtree;
import nz.amldock.ownership.StructureSide;
import nz.amldock.ownership.dto.PersonDto;
import nz.amldock.pep.PepCheck;
import nz.amldock.pep.PepCheckFields;
import nz.amldock.pep.PepCheckRepository;
import nz.amldock.property.Property;
import nz.amldock.property.PropertyRepository;
import nz.amldock.user.User;
import nz.amldock.user.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The natural people behind a branch's deals, as one list.
 *
 * <p>Every other beneficial-owner read in this codebase hangs off a single deal. The CDD registers
 * ask the other question — who has this branch done diligence on — and there was nothing to answer
 * it with.
 *
 * <p><strong>Reached through the deal, not through {@code deal_beneficial_owner}.</strong> That
 * link table only holds people who arrived on a scanned ID; an individual a reviewer typed in by
 * hand gets a person record but no link row, so joining through it would quietly drop them. The
 * structure is the complete path.
 *
 * <p>Authorisation is {@link DealScope}, so the register can only ever show people
 * standing on deals the caller could already open. An agent sees the individuals on their own
 * deals, a branch admin their branch's, a compliance officer their firm's.
 */
@Service
public class IndividualService {

    private final DealService dealService;
    private final DealListService dealList;
    private final IndividualQuery query;
    private final DealRepository deals;
    private final OwnershipStructureRepository structures;
    private final OwnershipNodeRepository nodes;
    private final BeneficialOwnerRepository owners;
    private final PropertyRepository properties;
    private final DocumentService documentService;
    private final OwnershipSubtree subtree;
    private final PepCheckRepository pepChecks;
    private final DealVersionPepCheckRepository versionPepChecks;
    private final UserRepository users;
    private final DealVersionRepository versions;
    private final DealVersionNodeRepository versionNodes;
    private final DealVersionPersonRepository versionPeople;
    private final DealVersionOwnerReader pastOwners;

    public IndividualService(DealService dealService,
                             DealListService dealList,
                             IndividualQuery query,
                             DealRepository deals,
                             OwnershipStructureRepository structures,
                             OwnershipNodeRepository nodes,
                             BeneficialOwnerRepository owners,
                             PropertyRepository properties,
                             DocumentService documentService,
                             OwnershipSubtree subtree,
                             PepCheckRepository pepChecks,
                             DealVersionPepCheckRepository versionPepChecks,
                             UserRepository users,
                             DealVersionRepository versions,
                             DealVersionNodeRepository versionNodes,
                             DealVersionPersonRepository versionPeople,
                             DealVersionOwnerReader pastOwners) {
        this.dealService = dealService;
        this.dealList = dealList;
        this.query = query;
        this.deals = deals;
        this.structures = structures;
        this.nodes = nodes;
        this.owners = owners;
        this.properties = properties;
        this.documentService = documentService;
        this.subtree = subtree;
        this.pepChecks = pepChecks;
        this.versionPepChecks = versionPepChecks;
        this.users = users;
        this.versions = versions;
        this.versionNodes = versionNodes;
        this.versionPeople = versionPeople;
        this.pastOwners = pastOwners;
    }

    /**
     * One page of the register. {@link IndividualQuery} filters, searches, scopes and orders in
     * SQL and returns the page's node ids; only those rows are then loaded and mapped.
     *
     * <p>The registers also return owners only a past verified version still has
     * ({@link IndividualQuery#registerPage}). Part of the filter
     * rather than an option, so nobody can be handed an incomplete register by accident.
     */
    @Transactional(readOnly = true)
    public PageResponse<IndividualRowDto> list(IndividualQuery.Filter filter, PageRequests paging) {
        DealScope scope = dealList.scopeForCurrentUser(filter.firmId(), filter.branchId());
        if (filter.keepsPast()) {
            IndividualQuery.RegisterPage found = query.registerPage(scope, filter, paging.size(), paging.offset());
            return PageResponse.of(registerRows(found.refs(), filter.pepFlagged()), paging, found.total(), found.exact());
        }
        IdPage ids = query.page(scope, filter, paging.size(), paging.offset());
        return PageResponse.of(rows(ids.ids(), filter.pepFlagged()), paging, ids.total(), ids.exact());
    }

    /**
     * The owner picker's search: live owners first, then those found only in a past verified version
     * of a deal (removed from it or renamed on it since), as one paged list.
     *
     * <p>Not {@link #list}: a search also offers an owner still on the deal under a name only an older
     * version has, and leaves out whoever is already on the deal being added to. The past owners match
     * on name and type alone, so any other filter leaves them out.
     */
    @Transactional(readOnly = true)
    public PageResponse<IndividualRowDto> search(IndividualQuery.Filter filter, PageRequests paging) {
        DealScope scope = dealList.scopeForCurrentUser(filter.firmId(), filter.branchId());
        IdPage live = query.page(scope, filter, paging.size(), paging.offset());
        List<IndividualRowDto> items = rows(live.ids(), filter.pepFlagged());
        // Past the count cap the live total is only a floor, so there is no telling where the past
        // owners would start; the term is far too broad to be picking from anyway.
        boolean livesOnly = !live.exact() || filter.residence() != null || filter.verification() != null
                || filter.pepFlagged();
        if (livesOnly) return PageResponse.of(items, paging, live.total(), live.exact());

        IdPage past = query.versionPage(scope, filter, paging.size() - live.ids().size(),
                Math.max(0, paging.offset() - live.total()));
        List<IndividualRowDto> all = new java.util.ArrayList<>(items);
        all.addAll(pastRows(past.ids(), false));
        return PageResponse.of(all, paging, live.total() + past.total(), past.exact());
    }

    /** Rows for a register that keeps past versions, in the order given, each from its live or version source. */
    private List<IndividualRowDto> registerRows(List<IndividualQuery.RegisterRef> refs, boolean withPep) {
        Map<Long, IndividualRowDto> live = byId(rows(refs.stream().filter(r -> r.versionNodeId() == null)
                .map(IndividualQuery.RegisterRef::nodeId).toList(), withPep), IndividualRowDto::nodeId);
        Map<Long, IndividualRowDto> past = byId(pastRows(
                distinct(refs, IndividualQuery.RegisterRef::versionNodeId), withPep), IndividualRowDto::versionNodeId);
        return refs.stream()
                .map(r -> r.versionNodeId() == null ? live.get(r.nodeId()) : past.get(r.versionNodeId()))
                .filter(java.util.Objects::nonNull).toList();
    }

    /**
     * Rows for the given version copies, in that order; {@link #rows} for owners no longer live.
     *
     * @param withPep also load the PEP result each version kept for its owner
     */
    private List<IndividualRowDto> pastRows(List<Long> versionNodeIds, boolean withPep) {
        if (versionNodeIds.isEmpty()) return List.of();
        Map<Long, DealVersionNode> nodeById = byId(versionNodes.findAllById(versionNodeIds), DealVersionNode::getId);
        List<DealVersionNode> page = versionNodeIds.stream().map(nodeById::get)
                .filter(java.util.Objects::nonNull).toList();
        List<Long> versionIds = distinct(page, DealVersionNode::getDealVersionId);
        Map<Long, DealVersion> versionById = byId(versions.findAllById(versionIds), DealVersion::getId);
        Map<Long, Deal> dealById = byId(
                deals.findAllById(distinct(List.copyOf(versionById.values()), DealVersion::getDealId)), Deal::getId);
        Map<Long, Property> propertyById = byId(
                properties.findAllById(distinct(List.copyOf(dealById.values()), Deal::getPropertyId)), Property::getId);
        Map<Long, Map<Long, DealVersionPerson>> peopleByVersion = versionPeople.findAllByDealVersionIdIn(versionIds)
                .stream().collect(Collectors.groupingBy(DealVersionPerson::getDealVersionId,
                        Collectors.toMap(DealVersionPerson::getBeneficialOwnerId, p -> p, (a, b) -> a)));
        Map<PastOwner, IndividualRowDto.PepSummary> pepByOwner = withPep ? pastPepSummaries(page) : Map.of();

        return page.stream().map(n -> {
            DealVersion version = versionById.get(n.getDealVersionId());
            Deal deal = version == null ? null : dealById.get(version.getDealId());
            if (deal == null) return null;   // removed between the id query and this load
            Property property = propertyById.get(deal.getPropertyId());
            DealVersionPerson person = n.getBeneficialOwnerId() == null ? null
                    : peopleByVersion.getOrDefault(version.getId(), Map.of()).get(n.getBeneficialOwnerId());
            return new IndividualRowDto(
                    n.getNodeId(),
                    n.getNodeType(),
                    // A version holds the client's side only (DealVersionService.snapshot).
                    StructureSide.subjectOf(deal.getTransactionType()),
                    deal.getPublicId(),
                    deal.getReference() != null ? deal.getReference() : "#" + deal.getPublicId(),
                    property == null ? null : DealService.formatAddress(property),
                    n.getDisplayName(),
                    n.getDateOfBirth() != null ? n.getDateOfBirth()
                            : (person == null ? null : person.getDateOfBirth()),
                    n.getNodeType() == NodeType.INDIVIDUAL
                            ? (person == null ? null : person.getCountryOfResidence())
                            : n.getJurisdictionCountry(),
                    n.getPersonRoles(),
                    n.getVerificationStatus(),
                    n.getVerifiedAt(),
                    n.getVerificationNotes(),
                    pepByOwner.get(new PastOwner(n.getDealVersionId(), n.getNodeId())),
                    n.getId(),
                    version.getVersionNo());
        }).filter(java.util.Objects::nonNull).toList();
    }

    /**
     * Rows for the given node ids, in that order. Bulk-loads each table once for the batch.
     *
     * @param withPep also load each owner's latest completed PEP check. Only the PEPs register asks,
     *                so the other registers pay nothing for it.
     */
    List<IndividualRowDto> rows(List<Long> nodeIds, boolean withPep) {
        if (nodeIds.isEmpty()) return List.of();
        Map<Long, OwnershipNode> nodeById = byId(nodes.findAllById(nodeIds), OwnershipNode::getId);
        List<OwnershipNode> page = nodeIds.stream().map(nodeById::get).filter(java.util.Objects::nonNull).toList();

        Map<Long, OwnershipStructure> structureById = byId(
                structures.findAllById(distinct(page, OwnershipNode::getOwnershipStructureId)), OwnershipStructure::getId);
        Map<Long, Deal> dealById = byId(deals.findAllById(structureById.values().stream()
                .map(OwnershipStructure::getDealId).distinct().toList()), Deal::getId);
        // Bulk-resolve, the same idiom the deals list uses: one query per lookup table rather
        // than one per row.
        Map<Long, BeneficialOwner> ownerById = byId(
                owners.findAllById(distinct(page, OwnershipNode::getBeneficialOwnerId)),
                BeneficialOwner::getId);
        Map<Long, Property> propertyById = byId(
                properties.findAllById(distinct(List.copyOf(dealById.values()), Deal::getPropertyId)), Property::getId);
        Map<Long, IndividualRowDto.PepSummary> pepByNode = withPep ? pepSummaries(nodeIds) : Map.of();

        return page.stream().map(n -> {
            OwnershipStructure structure = structureById.get(n.getOwnershipStructureId());
            Deal deal = structure == null ? null : dealById.get(structure.getDealId());
            if (deal == null) return null;   // removed between the id query and this load
            Property property = propertyById.get(deal.getPropertyId());
            // Null when the person record was deleted out from under the node: beneficial_owner_id
            // is ON DELETE SET NULL, and the node is still a row the register owes the reader.
            BeneficialOwner person = n.getBeneficialOwnerId() == null
                    ? null : ownerById.get(n.getBeneficialOwnerId());

            return new IndividualRowDto(
                    n.getId(),
                    n.getNodeType(),
                    structure.getSide(),
                    deal.getPublicId(),
                    // Matches how the deals list renders a reference that was never generated.
                    deal.getReference() != null ? deal.getReference() : "#" + deal.getPublicId(),
                    property == null ? null : DealService.formatAddress(property),
                    n.getDisplayName(),
                    // The node's copy first: extraction writes the person's and pushes it down, so
                    // the node carries what this deal was told, which is what this row is about.
                    // Person-shaped, so null for a company or a trust — a company has an
                    // incorporation date rather than a birthday. The registers render it as a dash.
                    n.getDateOfBirth() != null ? n.getDateOfBirth()
                            : (person == null ? null : person.getDateOfBirth()),
                    // The country that decides whether this owner is overseas, the same one the
                    // node's is_overseas is kept from (V71): where a person lives, or where an
                    // entity is incorporated or registered.
                    n.getNodeType() == NodeType.INDIVIDUAL
                            ? (person == null ? null : person.getCountryOfResidence())
                            : n.getJurisdictionCountry(),
                    n.getPersonRoles(),
                    n.getVerificationStatus(),
                    n.getVerifiedAt(),
                    n.getVerificationNotes(),
                    pepByNode.get(n.getId()));
        }).filter(java.util.Objects::nonNull).toList();
    }

    /** Each owner's latest completed PEP check, with the overriding reviewer named. */
    private Map<Long, IndividualRowDto.PepSummary> pepSummaries(List<Long> nodeIds) {
        List<PepCheck> latest = pepChecks.findLatestAnsweredByNodeIds(nodeIds);
        Map<Long, String> names = reviewerNames(latest);
        return latest.stream().collect(Collectors.toMap(PepCheck::getOwnershipNodeId,
                c -> pepSummary(c.getId(), c, names), (a, b) -> a));
    }

    /** An owner within one version. The same owner id appears in every version they were part of. */
    private record PastOwner(Long versionId, Long nodeId) {}

    /** The PEP result each version kept for its owner, with the overriding reviewer named. */
    private Map<PastOwner, IndividualRowDto.PepSummary> pastPepSummaries(List<DealVersionNode> page) {
        List<DealVersionPepCheck> kept = versionPepChecks.findAllByDealVersionIdInAndSourceNodeIdIn(
                distinct(page, DealVersionNode::getDealVersionId), distinct(page, DealVersionNode::getNodeId));
        Map<Long, String> names = reviewerNames(kept);
        return kept.stream().collect(Collectors.toMap(c -> new PastOwner(c.getDealVersionId(), c.getNodeId()),
                c -> pepSummary(c.getId(), c, names)));
    }

    private static IndividualRowDto.PepSummary pepSummary(Long id, PepCheckFields c, Map<Long, String> names) {
        return new IndividualRowDto.PepSummary(id, c.getStatus(), c.getCompletedAt(), c.getMatchCount(),
                c.getOverrideByUserId() == null ? null : names.get(c.getOverrideByUserId()),
                c.getOverrideNote(), c.getOverrideAt());
    }

    /** Whoever overrode these checks, named as the PEP tab names them: full name, else email. */
    private Map<Long, String> reviewerNames(List<? extends PepCheckFields> checks) {
        return users.findAllById(distinct(checks, PepCheckFields::getOverrideByUserId)).stream()
                .collect(Collectors.toMap(User::getId, u -> u.getFullName() != null ? u.getFullName() : u.getEmail()));
    }

    /** Most rows one export will write. Far above any real register; a guard, not a feature. */
    static final int EXPORT_MAX_ROWS = 100_000;
    private static final int EXPORT_CHUNK = 1_000;

    /**
     * Every row matching the filter as CSV, written in chunks so memory stays flat however large
     * the register. Columns match what the registers exported when the CSV was built in the
     * browser; the exceptions register (filtered on a verification outcome) dates its rows by
     * verification instead of showing birth date and residence.
     *
     * @return how many rows were written
     */
    @Transactional(readOnly = true)
    public int export(IndividualQuery.Filter filter, Appendable out) throws java.io.IOException {
        DealScope scope = dealList.scopeForCurrentUser(filter.firmId(), filter.branchId());
        boolean peps = filter.pepFlagged();
        boolean exceptions = !peps && filter.verification() != null;
        out.append(peps ? IndividualCsv.PEP_HEADERS
                : exceptions ? IndividualCsv.EXCEPTION_HEADERS : IndividualCsv.REGISTER_HEADERS).append('\n');
        int written = 0;
        Long lastNodeId = null;
        for (long offset = 0; written < EXPORT_MAX_ROWS; offset += EXPORT_CHUNK) {
            int fetched;
            List<IndividualRowDto> chunk;
            if (filter.keepsPast()) {
                var refs = query.registerAfter(scope, filter, EXPORT_CHUNK, lastNodeId);
                fetched = refs.size();
                if (fetched > 0) lastNodeId = refs.get(fetched - 1).nodeId();
                chunk = registerRows(refs, peps);
            } else {
                List<Long> ids = query.page(scope, filter, EXPORT_CHUNK, offset).ids();
                fetched = ids.size();
                chunk = rows(ids, peps);
            }
            for (IndividualRowDto r : chunk) {
                out.append(peps ? IndividualCsv.pepRow(r)
                        : exceptions ? IndividualCsv.exceptionRow(r) : IndividualCsv.registerRow(r)).append('\n');
                if (++written >= EXPORT_MAX_ROWS) break;
            }
            if (fetched < EXPORT_CHUNK) break;
        }
        return written;
    }

    /**
     * One individual in full: everything a reviewer needs to recognise a person, and everything
     * worth copying onto a new owner on another deal.
     *
     * <p>Authorisation is {@link DealService#get(Long)}, which runs the same per-deal read check as
     * opening the deal itself. Deliberately that rather than a rule of its own — a person is
     * readable exactly because their file is, and a second copy of that rule could only ever drift
     * from the first.
     *
     * <p>Fetched one at a time, for the row somebody expanded. {@link IndividualRowDto} stays thin
     * because it is fetched by the hundred.
     */
    @Transactional(readOnly = true)
    public IndividualDetailDto detail(Long nodeId) {
        OwnershipNode node = nodes.findById(nodeId)
                .orElseThrow(() -> new NotFoundException("Owner " + nodeId + " not found"));
        OwnershipStructure structure = structures.findById(node.getOwnershipStructureId())
                .orElseThrow(() -> new NotFoundException("Structure for node " + nodeId + " not found"));

        // Throws when this caller may not read the deal. That is the whole authorisation story.
        DealDto deal = dealService.get(structure.getDealId());

        String address = addressOf(deal);
        // Null when the person record was deleted out from under the node — beneficial_owner_id is
        // ON DELETE SET NULL, and the node is still a real answer to "who is on this deal".
        BeneficialOwner person = node.getBeneficialOwnerId() == null ? null
                : owners.findById(node.getBeneficialOwnerId()).orElse(null);

        // An entity is copied with everyone beneath it, so the picker is told who that is. Read
        // with the deal check above already passed: the owners beneath sit on the same deal.
        List<OwnershipSubtree.Line> beneath = List.of();
        int documentsBeneath = 0;
        if (node.getNodeType() != NodeType.INDIVIDUAL) {
            beneath = subtree.outline(subtree.below(node));
            for (OwnershipSubtree.Line line : beneath) {
                documentsBeneath += documentService.listForNode(line.nodeId()).size();
            }
        }

        return describe(node, person, deal, address,
                // Through DocumentService rather than the repositories, so this list and the node
                // Documents tab can never disagree about what is on the file. It unions the node
                // documents with the person scans, which is the set the copy takes.
                documentService.listForNode(nodeId).stream().map(IndividualService::summarise).toList(),
                beneath, documentsBeneath, null, null);
    }

    /**
     * {@link #detail}, for an owner found in a past verified version: as that version recorded them,
     * which is also what a copy takes. The same authorisation, against the version's deal.
     */
    @Transactional(readOnly = true)
    public IndividualDetailDto pastDetail(Long versionNodeId) {
        DealVersionOwnerReader.PastOwner past = pastOwners.read(versionNodeId);
        DealDto deal = dealService.get(past.dealId());

        DealVersionNode node = past.owner();
        List<OwnershipSubtree.Line> beneath = List.of();
        int documentsBeneath = 0;
        if (node.getNodeType() != NodeType.INDIVIDUAL) {
            beneath = subtree.outline(past.walk());
            for (OwnershipNodeFields n : past.walk().nodes()) {
                if (!n.getNodeId().equals(node.getNodeId())) {
                    documentsBeneath += past.documentsOf(n).size();
                }
            }
        }
        return describe(node, past.personOf(node), deal, addressOf(deal),
                past.documentsOf(node).stream()
                        .map(d -> new IndividualDetailDto.DocumentSummary(d.getDocumentId(), d.getOriginalFilename(),
                                d.getDocumentType(), d.getIdSide(), d.getSizeBytes()))
                        .toList(),
                beneath, documentsBeneath, versionNodeId, past.version().getVersionNo());
    }

    private String addressOf(DealDto deal) {
        return deal.property() == null ? null
                : properties.findById(deal.property().id()).map(DealService::formatAddress).orElse(null);
    }

    private static IndividualDetailDto describe(OwnershipNodeFields node, BeneficialOwnerFields person,
                                                DealDto deal, String address,
                                                List<IndividualDetailDto.DocumentSummary> documents,
                                                List<OwnershipSubtree.Line> beneath, int documentsBeneath,
                                                Long versionNodeId, Integer versionNo) {
        return new IndividualDetailDto(
                node.getNodeId(),
                deal.id(),
                // Matches how the register renders a reference that was never generated.
                deal.reference() != null ? deal.reference() : "#" + deal.id(),
                address,
                node.getDisplayName(),
                node.getDateOfBirth(),
                node.getIdDocumentType(),
                node.getIdDocumentNumber(),
                node.getIdDocumentCountry(),
                node.getPersonRoles(),
                node.getVerificationStatus(),
                person == null ? null : PersonDto.from(person),
                documents,
                node.getNodeType(),
                node.getNodeType() == NodeType.INDIVIDUAL ? null : new IndividualDetailDto.EntityFacts(
                        node.getCompanyNumber(), node.getBusinessNumber(), node.getJurisdictionCountry(),
                        node.getIncorporationDate(), node.getRegisteredOffice(), node.getTrustName(),
                        node.getTrustType(), node.getSettlorName()),
                beneath,
                documentsBeneath,
                versionNodeId,
                versionNo);
    }

    private static IndividualDetailDto.DocumentSummary summarise(DocumentDto d) {
        return new IndividualDetailDto.DocumentSummary(
                d.id(), d.originalFilename(), d.documentType(), d.idSide(), d.sizeBytes());
    }

    private static <T> List<Long> distinct(List<T> rows, Function<T, Long> id) {
        return rows.stream().map(id).filter(java.util.Objects::nonNull).distinct().toList();
    }

    private static <T> Map<Long, T> byId(List<T> rows, Function<T, Long> id) {
        return rows.stream().collect(Collectors.toMap(id, r -> r, (a, b) -> a));
    }
}
