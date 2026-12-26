package nz.amldock.ownership;

import com.fasterxml.jackson.databind.ObjectMapper;
import nz.amldock.beneficialowner.BeneficialOwner;
import nz.amldock.beneficialowner.BeneficialOwnerRepository;
import nz.amldock.beneficialowner.DealBeneficialOwner;
import nz.amldock.beneficialowner.DealBeneficialOwnerRepository;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.deal.Deal;
import nz.amldock.deal.DealLifecycleService;
import nz.amldock.deal.DealRepository;
import nz.amldock.deal.DealStatus;
import nz.amldock.document.Document;
import nz.amldock.document.DocumentStatus;
import nz.amldock.document.DocumentType;
import nz.amldock.document.OcrStatus;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.ownership.dto.CreateEdgeRequest;
import nz.amldock.ownership.dto.CreateNodeRequest;
import nz.amldock.ownership.dto.NodeDto;
import nz.amldock.ownership.dto.PersonPatch;
import nz.amldock.ownership.dto.UpdateNodeRequest;
import nz.amldock.ownership.dto.VerifyNodeRequest;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The rules the ownership graph enforces that a schema cannot.
 *
 * <p>Two of them, and both span more than one row: an individual is always a leaf, and an
 * individual always has a person record behind them. A CHECK constraint can see neither.
 */
@ExtendWith(MockitoExtension.class)
class OwnershipServiceTest {

    static final Long DEAL_ID = 1L;
    static final Long BRANCH_ID = 10L;
    static final Long FIRM_ID = 100L;
    static final Long STRUCTURE_ID = 20L;

    @Mock OwnershipStructureRepository structures;
    @Mock OwnershipNodeRepository nodes;
    @Mock OwnershipEdgeRepository edges;
    @Mock DealRepository deals;
    @Mock FirmBranchRepository branches;
    @Mock DealLifecycleService lifecycle;
    @Mock BeneficialOwnerRepository owners;
    @Mock DealBeneficialOwnerRepository ownerLinks;
    @Mock nz.amldock.deal.DealRiskService risk;
    @Mock nz.amldock.document.DocumentRepository documents;
    @Mock nz.amldock.document.storage.FileStorageService storage;
    @Mock nz.amldock.audit.AuditService audit;
    @Mock nz.amldock.user.UserRepository users;
    @Mock nz.amldock.deal.version.DealVersionDocumentRepository versionDocuments;
    @Mock nz.amldock.pep.PepCheckService pepChecks;

    OwnershipService service;
    Deal deal;

    private final AtomicLong nextNodeId = new AtomicLong(1000);

    @BeforeEach
    void setUp() {
        service = new OwnershipService(structures, nodes, edges, deals, branches, lifecycle,
                owners, ownerLinks, risk, documents, storage, audit, users, versionDocuments,
                new VerificationReset(nodes, audit), new OwnershipSubtree(nodes, edges),
                org.mockito.Mockito.mock(nz.amldock.deal.version.DealVersionOwnerReader.class), pepChecks);

        deal = new Deal();
        ReflectionTestUtils.setField(deal, "id", DEAL_ID);
        deal.setFirmBranchId(BRANCH_ID);

        FirmBranch branch = new FirmBranch();
        branch.setRealEstateFirmId(FIRM_ID);

        OwnershipStructure structure = new OwnershipStructure();
        ReflectionTestUtils.setField(structure, "id", STRUCTURE_ID);
        structure.setDealId(DEAL_ID);

        lenient().when(deals.findById(DEAL_ID)).thenReturn(Optional.of(deal));
        lenient().when(branches.findById(BRANCH_ID)).thenReturn(Optional.of(branch));
        lenient().when(structures.findSubjectOf(any())).thenReturn(Optional.of(structure));
        lenient().when(structures.findByDealIdAndSide(DEAL_ID, StructureSide.VENDOR)).thenReturn(Optional.of(structure));
        lenient().when(structures.findById(STRUCTURE_ID)).thenReturn(Optional.of(structure));
        // Like the real repository, save hands back what it saved: the copy reads the new id off it.
        lenient().when(documents.save(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(nodes.save(any())).thenAnswer(i -> {
            OwnershipNode n = i.getArgument(0);
            if (n.getId() == null) ReflectionTestUtils.setField(n, "id", nextNodeId.incrementAndGet());
            return n;
        });
        lenient().when(documents.findAllByOwnershipNodeIdIn(any())).thenReturn(List.of());
        lenient().when(owners.save(any())).thenAnswer(i -> {
            BeneficialOwner o = i.getArgument(0);
            if (o.getId() == null) ReflectionTestUtils.setField(o, "id", 500L);
            return o;
        });

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        new UserPrincipal(7L, "officer@firm.nz", "Officer",
                                Role.AML_COMPLIANCE_OFFICER, FIRM_ID, BRANCH_ID, true),
                        null, List.of()));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    /* ---------- an individual is always a leaf ---------- */

    @Test
    void anIndividualCannotOwnAnotherNode() {
        OwnershipNode person = node(1L, NodeType.INDIVIDUAL, "Anna Eriksson");
        OwnershipNode company = node(2L, NodeType.PRIVATE_COMPANY, "Eriksson Holdings");
        stubNodes(person, company);

        assertThatThrownBy(() -> service.createEdge(DEAL_ID, new CreateEdgeRequest(1L, 2L, null, null)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Anna Eriksson");

        verify(edges, never()).save(any());
    }

    @Test
    void anEntityCanOwnAnIndividual() {
        // The same edge the other way round is the ordinary case and must still work.
        OwnershipNode person = node(1L, NodeType.INDIVIDUAL, "Anna Eriksson");
        OwnershipNode company = node(2L, NodeType.PRIVATE_COMPANY, "Eriksson Holdings");
        stubNodes(person, company);
        when(edges.findByParentNodeIdAndChildNodeId(2L, 1L)).thenReturn(Optional.empty());
        when(edges.findAllByParentNodeId(1L)).thenReturn(List.of());
        when(edges.save(any())).thenAnswer(i -> i.getArgument(0));

        service.createEdge(DEAL_ID, new CreateEdgeRequest(2L, 1L, null, EdgeRole.SHAREHOLDER));

        verify(edges).save(any(OwnershipEdge.class));
        // Nesting changes what the child's answers count for, so the rating is worked again.
        verify(risk).recomputeFor(DEAL_ID);
    }

    @Test
    void aNodeWithChildrenCannotBecomeAnIndividual() {
        OwnershipNode company = node(2L, NodeType.PRIVATE_COMPANY, "Eriksson Holdings");
        stubNodes(company);
        when(edges.findAllByParentNodeId(2L)).thenReturn(List.of(new OwnershipEdge()));

        assertThatThrownBy(() -> service.updateNode(DEAL_ID, 2L, patch(NodeType.INDIVIDUAL, null)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Detach them first");

        assertThat(company.getNodeType()).isEqualTo(NodeType.PRIVATE_COMPANY);
    }

    /* ---------- an individual always has a person ---------- */

    @Test
    void creatingAnIndividualCreatesTheirPersonRecordAndDealLink() {
        // The shared fields live on beneficial_owner, so a node without one has nowhere to put
        // an email address and the form would silently discard what is typed into it.
        NodeDto created = service.createNode(DEAL_ID, createRequest(NodeType.INDIVIDUAL, "Anna Eriksson"));

        ArgumentCaptor<BeneficialOwner> person = ArgumentCaptor.forClass(BeneficialOwner.class);
        verify(owners).save(person.capture());
        assertThat(person.getValue().getRealEstateFirmId()).isEqualTo(FIRM_ID);
        assertThat(person.getValue().getFullName()).isEqualTo("Anna Eriksson");

        verify(ownerLinks).save(any(DealBeneficialOwner.class));
        assertThat(created.beneficialOwnerId()).isEqualTo(500L);
        assertThat(created.person()).isNotNull();
    }

    @Test
    void creatingAnEntityCreatesNoPersonRecord() {
        service.createNode(DEAL_ID, createRequest(NodeType.TRUST, "The Eriksson Family Trust"));

        verify(owners, never()).save(any());
        verify(ownerLinks, never()).save(any());
    }

    /* ---------- the shared person block ---------- */

    @Test
    void patchingThePersonWritesTheSharedRecordAndRenamesTheNode() {
        OwnershipNode person = node(1L, NodeType.INDIVIDUAL, "Unread ID - licence.jpg");
        person.setBeneficialOwnerId(500L);
        stubNodes(person);
        BeneficialOwner owner = owner(500L, FIRM_ID);
        when(owners.findById(500L)).thenReturn(Optional.of(owner));

        service.updateNode(DEAL_ID, 1L, patch(null, new PersonPatch(
                "Anna Eriksson", "anna@example.com", "NZ", "21 555 0123", "Architect",
                "Sale of a rental property, evidenced by the settlement statement", "SE",
                "12 Storgatan, Stockholm")));

        assertThat(owner.getFullName()).isEqualTo("Anna Eriksson");
        assertThat(owner.getEmail()).isEqualTo("anna@example.com");
        assertThat(owner.getPhoneCountry()).isEqualTo("NZ");
        assertThat(owner.getCountryOfResidence()).isEqualTo("SE");
        assertThat(owner.getPhysicalAddress()).isEqualTo("12 Storgatan, Stockholm");
        assertThat(owner.getOccupation()).isEqualTo("Architect");
        // display_name is NOT NULL and is what the tree renders, so it follows the name.
        assertThat(person.getDisplayName()).isEqualTo("Anna Eriksson");
    }

    @Test
    void aBlankFieldClearsItButANullOneLeavesItAlone() {
        OwnershipNode person = node(1L, NodeType.INDIVIDUAL, "Anna Eriksson");
        person.setBeneficialOwnerId(500L);
        stubNodes(person);
        BeneficialOwner owner = owner(500L, FIRM_ID);
        owner.setEmail("old@example.com");
        owner.setOccupation("Architect");
        when(owners.findById(500L)).thenReturn(Optional.of(owner));

        service.updateNode(DEAL_ID, 1L,
                patch(null, new PersonPatch(null, "", null, null, null, null, null, null)));

        assertThat(owner.getEmail()).isNull();          // "" is an instruction to clear
        assertThat(owner.getOccupation()).isEqualTo("Architect");  // null is "leave alone"
    }

    @Test
    void aPersonBelongingToAnotherFirmIsRefused() {
        // The write leaves the deal, so it cannot inherit authorisation from the deal-scoped URL.
        OwnershipNode person = node(1L, NodeType.INDIVIDUAL, "Anna Eriksson");
        person.setBeneficialOwnerId(500L);
        stubNodes(person);
        BeneficialOwner otherFirmsPerson = owner(500L, 999L);
        when(owners.findById(500L)).thenReturn(Optional.of(otherFirmsPerson));

        assertThatThrownBy(() -> service.updateNode(DEAL_ID, 1L,
                patch(null, new PersonPatch(null, "leaked@example.com", null, null, null, null, null, null))))
                .isInstanceOf(ForbiddenException.class);

        assertThat(otherFirmsPerson.getEmail()).isNull();
    }

    /* ---------- deleting a node ---------- */

    @Test
    void deletingAHandAddedIndividualRemovesTheirPersonRecord() {
        // Nobody scanned an ID for them, so the person exists only as this node. Leaving them
        // behind would leave a name on the deal's people list that is nowhere in the structure.
        OwnershipNode person = node(1L, NodeType.INDIVIDUAL, "Anna Eriksson");
        person.setBeneficialOwnerId(500L);
        stubNodes(person);
        when(edges.findAllByParentNodeId(1L)).thenReturn(List.of());
        when(edges.findAllByChildNodeId(1L)).thenReturn(List.of());
        when(ownerLinks.findAllByDealIdOrderByCreatedAtAsc(DEAL_ID))
                .thenReturn(List.of(new DealBeneficialOwner(DEAL_ID, 500L, null)));
        when(ownerLinks.countByBeneficialOwnerId(500L)).thenReturn(0L);

        service.deleteNode(DEAL_ID, 1L, false);

        verify(owners).deleteById(500L);
    }

    @Test
    void deletingAScannedIndividualLeavesTheirPersonRecordAlone() {
        // Their evidence is still in the deal. Removing them is the document lifecycle's call —
        // the source document on the link is what tells the two cases apart.
        OwnershipNode person = node(1L, NodeType.INDIVIDUAL, "Anna Eriksson");
        person.setBeneficialOwnerId(500L);
        stubNodes(person);
        when(edges.findAllByParentNodeId(1L)).thenReturn(List.of());
        when(edges.findAllByChildNodeId(1L)).thenReturn(List.of());
        when(ownerLinks.findAllByDealIdOrderByCreatedAtAsc(DEAL_ID))
                .thenReturn(List.of(new DealBeneficialOwner(DEAL_ID, 500L, 77L)));

        service.deleteNode(DEAL_ID, 1L, false);

        verify(owners, never()).deleteById(anyLong());
        verify(ownerLinks, never()).delete(any());
    }

    /* ---------- the deal's risk follows the node (V35) ---------- */

    @Test
    void savingACompanyAnswerRecomputesTheDealsRisk() {
        OwnershipNode company = node(2L, NodeType.PRIVATE_COMPANY, "Eriksson Holdings");
        stubNodes(company);

        service.updateNode(DEAL_ID, 2L, patchOf(Map.of("nomineeStatus", "YES")));

        assertThat(company.getNomineeStatus()).isEqualTo(NomineeStatus.YES);
        verify(risk).recomputeFor(DEAL_ID);
    }

    @Test
    void theRecomputeRunsOnEverySaveNotJustRiskBearingOnes() {
        // Deciding whether this particular patch touched a risk-bearing field would be a second
        // copy of the rule, living somewhere the rule cannot see.
        OwnershipNode company = node(2L, NodeType.PRIVATE_COMPANY, "Eriksson Holdings");
        stubNodes(company);

        service.updateNode(DEAL_ID, 2L, patchOf(Map.of("companyPersonalAssets", true)));

        verify(risk).recomputeFor(DEAL_ID);
    }

    @Test
    void deletingTheNodeThatRaisedTheRiskRecomputesToo() {
        OwnershipNode company = node(2L, NodeType.PRIVATE_COMPANY, "Eriksson Holdings");
        company.setNomineeStatus(NomineeStatus.YES);
        stubNodes(company);
        when(edges.findAllByParentNodeId(2L)).thenReturn(List.of());
        when(edges.findAllByChildNodeId(2L)).thenReturn(List.of());

        service.deleteNode(DEAL_ID, 2L, false);

        verify(risk).recomputeFor(DEAL_ID);
    }

    @Test
    void theCompanyBlockRoundTripsThroughACreate() {
        NodeDto created = service.createNode(DEAL_ID, JSON.convertValue(Map.of(
                "nodeType", NodeType.PRIVATE_COMPANY,
                "displayName", "Eriksson Holdings",
                "jurisdictionCountry", "NZ",
                "businessNumber", "9429039000123",
                "companyNumber", "1234567",
                "companyHasConstitution", true,
                "nomineeStatus", "NOT_ASKED",
                "companyComplexOwnership", false,
                "companyNewDeveloper", true), CreateNodeRequest.class));

        assertThat(created.jurisdictionCountry()).isEqualTo("NZ");
        assertThat(created.businessNumber()).isEqualTo("9429039000123");
        assertThat(created.companyNumber()).isEqualTo("1234567");
        assertThat(created.companyHasConstitution()).isTrue();
        assertThat(created.nomineeStatus()).isEqualTo(NomineeStatus.NOT_ASKED);
        assertThat(created.companyNewDeveloper()).isTrue();
        // No person record: only individuals get one.
        assertThat(created.person()).isNull();
    }

    @Test
    void theTrustBlockRoundTripsThroughACreate() {
        NodeDto created = service.createNode(DEAL_ID, JSON.convertValue(Map.of(
                "nodeType", NodeType.TRUST,
                "displayName", "The Eriksson Family Trust",
                "trustType", "FAMILY",
                "trustDiscretionary", true,
                "trustHoldingComplexity", "EXTENSIVE_DIVERSE_PORTFOLIO"), CreateNodeRequest.class));

        assertThat(created.trustType()).isEqualTo(TrustType.FAMILY);
        assertThat(created.trustDiscretionary()).isTrue();
        assertThat(created.trustHoldingComplexity())
                .isEqualTo(TrustHoldingComplexity.EXTENSIVE_DIVERSE_PORTFOLIO);
        // Creating the node is one of the ways the deal's rating can move.
        verify(risk).recomputeFor(DEAL_ID);
    }

    @Test
    void aJurisdictionOnlyTypeRoundTripsThroughACreate() {
        // Society, charity, agency and estate share one shape: a name and where they are
        // governed from. None of them is incorporated, which is why the column is not named
        // for incorporation any more.
        NodeDto created = service.createNode(DEAL_ID, JSON.convertValue(Map.of(
                "nodeType", NodeType.DECEASED_ESTATE,
                "displayName", "Estate of A. Eriksson",
                "jurisdictionCountry", "NZ"), CreateNodeRequest.class));

        assertThat(created.jurisdictionCountry()).isEqualTo("NZ");
        assertThat(created.person()).isNull();
    }

    @Test
    void aPartnershipCarriesItsOwnSourceOfFunds() {
        // Node-level: a partnership is not a person and has no beneficial_owner record for
        // the person-level field to live on.
        NodeDto created = service.createNode(DEAL_ID, JSON.convertValue(Map.of(
                "nodeType", NodeType.PARTNERSHIP,
                "displayName", "Eriksson & Co",
                "sourceOfFunds", "Partner capital contributions",
                "reference", "DEAL-2026-0001"), CreateNodeRequest.class));

        assertThat(created.sourceOfFunds()).isEqualTo("Partner capital contributions");
        assertThat(created.reference()).isEqualTo("DEAL-2026-0001");
    }

    /* ---------- helpers ---------- */

    /* ---------- documents follow a person onto a new deal ---------- */

    /* ---------- editing a verified owner withdraws the verification ---------- */

    private OwnershipNode verifiedCompany() {
        OwnershipNode c = node(2L, NodeType.PRIVATE_COMPANY, "Eriksson Holdings");
        c.setNotes("Trading company");
        c.setVerificationStatus(NodeVerificationStatus.VERIFIED_WITH_EXCEPTION);
        c.setVerificationNotes("Registry extract sighted instead of constitution");
        c.setVerifiedByUserId(7L);
        c.setVerifiedAt(java.time.Instant.now());
        stubNodes(c);
        return c;
    }

    @Test
    void changingADetailClearsTheVerification() {
        OwnershipNode c = verifiedCompany();

        service.updateNode(DEAL_ID, 2L, patchOf(Map.of("notes", "Now a holding company")));

        assertThat(c.getVerificationStatus()).isEqualTo(NodeVerificationStatus.NOT_STARTED);
        assertThat(c.getVerifiedByUserId()).isNull();
        assertThat(c.getVerifiedAt()).isNull();
        assertThat(c.getVerificationNotes()).isNull();
    }

    @Test
    void typeAndShareDoNotClearTheVerification() {
        OwnershipNode c = verifiedCompany();

        service.updateNode(DEAL_ID, 2L, patchOf(Map.of(
                "personRoles", List.of("EFFECTIVE_CONTROLLER"), "propertyPercentage", 40)));

        assertThat(c.getVerificationStatus()).isEqualTo(NodeVerificationStatus.VERIFIED_WITH_EXCEPTION);
        assertThat(c.getVerifiedByUserId()).isEqualTo(7L);
    }

    @Test
    void resendingTheSameDetailsDoesNotClearTheVerification() {
        // The form sends every field on every Update, so only a real change may count.
        OwnershipNode c = verifiedCompany();

        service.updateNode(DEAL_ID, 2L, patchOf(Map.of(
                "displayName", "Eriksson Holdings", "notes", "Trading company")));

        assertThat(c.getVerificationStatus()).isEqualTo(NodeVerificationStatus.VERIFIED_WITH_EXCEPTION);
    }

    /* ---------- identity across deals ---------- */

    @Test
    void aCopyFromThePickerCarriesItsSourcesIdentity() {
        // The link the Verification tab's trail is built on.
        OwnershipNode source = node(1L, NodeType.INDIVIDUAL, "Anna Eriksson");
        stubNodes(source);

        service.createNode(DEAL_ID, copyRequest("Anna Eriksson", 1L));

        ArgumentCaptor<OwnershipNode> saved = ArgumentCaptor.forClass(OwnershipNode.class);
        verify(nodes).save(saved.capture());
        assertThat(saved.getValue().getIdentityKey()).isEqualTo(source.getIdentityKey());
    }

    @Test
    void aNodeEnteredByHandIsItsOwnIdentity() {
        OwnershipNode other = node(1L, NodeType.INDIVIDUAL, "Anna Eriksson");

        service.createNode(DEAL_ID, JSON.convertValue(Map.of(
                "nodeType", NodeType.INDIVIDUAL, "displayName", "Anna Eriksson"), CreateNodeRequest.class));

        ArgumentCaptor<OwnershipNode> saved = ArgumentCaptor.forClass(OwnershipNode.class);
        verify(nodes).save(saved.capture());
        assertThat(saved.getValue().getIdentityKey()).isNotNull().isNotEqualTo(other.getIdentityKey());
    }

    @Test
    void copyingAnIndividualGivesEachDocumentItsOwnObject() {
        // The point of the whole feature. A second row pointing at the source key would mean
        // whichever deal is tidied first deletes the other one's evidence, because neither
        // stripDocuments nor DocumentService.delete counts references before calling delete.
        OwnershipNode source = node(1L, NodeType.INDIVIDUAL, "Anna Eriksson");
        stubNodes(source);
        stubDocumentsOn(source,
                doc(90L, "deals/9/nodes/1/aaa-passport.jpg", "passport.jpg", OcrStatus.DONE),
                doc(91L, "deals/9/nodes/1/bbb-licence.jpg", "licence.jpg", OcrStatus.DONE));

        NodeDto created = service.createNode(DEAL_ID, copyRequest("Anna Eriksson", 1L));

        ArgumentCaptor<String> from = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> to = ArgumentCaptor.forClass(String.class);
        verify(storage, times(2)).copy(from.capture(), to.capture());
        assertThat(from.getAllValues()).containsExactly(
                "deals/9/nodes/1/aaa-passport.jpg", "deals/9/nodes/1/bbb-licence.jpg");
        // Every destination is new, and filed where an upload on this node would have landed.
        assertThat(to.getAllValues()).doesNotContainAnyElementsOf(from.getAllValues());
        assertThat(to.getAllValues())
                .allSatisfy(k -> assertThat(k).startsWith("deals/" + DEAL_ID + "/nodes/" + created.id() + "/"));
        assertThat(to.getAllValues()).doesNotHaveDuplicates();

        ArgumentCaptor<Document> saved = ArgumentCaptor.forClass(Document.class);
        verify(documents, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).allSatisfy(d -> {
            assertThat(d.getS3Key()).isIn(to.getAllValues());
            assertThat(d.getDealId()).isEqualTo(DEAL_ID);
            assertThat(d.getStatus()).isEqualTo(DocumentStatus.ACTIVE);
            // Set, or stripDocuments never finds this row again and its object is stranded.
            assertThat(d.getOwnershipNodeId()).isEqualTo(created.id());
            // Null, or removeIfOrphaned hard-deletes this node when the last copy is deleted.
            assertThat(d.getBeneficialOwnerId()).isNull();
        });
    }

    @Test
    void aCopiedDocumentIsNeverQueuedForExtraction() {
        // Textract is billed by the page and these are the same bytes. The queue claims PENDING
        // rows, so DONE and NOT_APPLICABLE are both invisible to it — but PENDING would not be.
        OwnershipNode source = node(1L, NodeType.INDIVIDUAL, "Anna Eriksson");
        stubNodes(source);
        Document read = doc(90L, "deals/9/nodes/1/aaa.jpg", "read.jpg", OcrStatus.DONE);
        read.setOcrRawText("ERIKSSON<<ANNA");
        Document waiting = doc(91L, "deals/9/nodes/1/bbb.jpg", "waiting.jpg", OcrStatus.PENDING);
        stubDocumentsOn(source, read, waiting);

        service.createNode(DEAL_ID, copyRequest("Anna Eriksson", 1L));

        ArgumentCaptor<Document> saved = ArgumentCaptor.forClass(Document.class);
        verify(documents, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).allSatisfy(d -> {
            assertThat(d.getOcrStatus()).isNotEqualTo(OcrStatus.PENDING);
            assertThat(d.getOcrNextAttemptAt()).isNull();
            assertThat(d.getOcrClaimedAt()).isNull();
            assertThat(d.getOcrAttemptCount()).isZero();
        });
        // What was read off those exact bytes travels with them; what was never read does not
        // become a claim that it was.
        assertThat(saved.getAllValues().get(0).getOcrStatus()).isEqualTo(OcrStatus.DONE);
        assertThat(saved.getAllValues().get(0).getOcrRawText()).isEqualTo("ERIKSSON<<ANNA");
        assertThat(saved.getAllValues().get(1).getOcrStatus()).isEqualTo(OcrStatus.NOT_APPLICABLE);
    }

    @Test
    void theCopyTakesTheScansHangingOffThePersonToo() {
        // A scanned ID has a beneficial_owner_id and a null ownership_node_id, so a node-only
        // lookup would miss exactly the passport that justifies the verification status.
        OwnershipNode source = node(1L, NodeType.INDIVIDUAL, "Anna Eriksson");
        source.setBeneficialOwnerId(42L);
        stubNodes(source);
        lenient().when(documents.findAllByOwnershipNodeIdAndStatusOrderByCreatedAtDesc(
                1L, DocumentStatus.ACTIVE)).thenReturn(List.of());
        lenient().when(documents.findAllByBeneficialOwnerIdAndStatus(42L, DocumentStatus.ACTIVE))
                .thenReturn(List.of(doc(90L, "deals/9/scan.jpg", "scan.jpg", OcrStatus.DONE)));

        service.createNode(DEAL_ID, copyRequest("Anna Eriksson", 1L));

        verify(storage).copy(eq("deals/9/scan.jpg"), any());
        verify(documents).save(any(Document.class));
    }

    @Test
    void documentsAreNotTakenFromADealTheCallerCannotRead() {
        Deal other = new Deal();
        ReflectionTestUtils.setField(other, "id", 99L);
        other.setFirmBranchId(BRANCH_ID);
        OwnershipStructure otherStructure = new OwnershipStructure();
        ReflectionTestUtils.setField(otherStructure, "id", 77L);
        otherStructure.setDealId(99L);

        OwnershipNode source = node(1L, NodeType.INDIVIDUAL, "Anna Eriksson");
        source.setOwnershipStructureId(77L);
        stubNodes(source);
        lenient().when(structures.findById(77L)).thenReturn(Optional.of(otherStructure));
        lenient().when(deals.findById(99L)).thenReturn(Optional.of(other));
        // Lenient: assertCanRead is also called for the deal being added to, and that one must
        // pass. A strict stub would fail on the very call the feature depends on.
        lenient().doThrow(new ForbiddenException("Not your firm's deal"))
                .when(lifecycle).assertCanRead(eq(other), any(), any());

        // The URL names the deal being added to. Nothing on it speaks for the deal being read.
        assertThatThrownBy(() -> service.createNode(DEAL_ID, copyRequest("Anna Eriksson", 1L)))
                .isInstanceOf(ForbiddenException.class);

        verify(storage, never()).copy(any(), any());
        verify(documents, never()).save(any(Document.class));
    }

    @Test
    void aFailedCopySweepsTheObjectsItAlreadyWrote() {
        // The transaction rolls the rows back. The bucket has no transaction, so without the
        // sweep the first object would sit there referenced by nothing, forever.
        OwnershipNode source = node(1L, NodeType.INDIVIDUAL, "Anna Eriksson");
        stubNodes(source);
        stubDocumentsOn(source,
                doc(90L, "deals/9/first.jpg", "first.jpg", OcrStatus.DONE),
                doc(91L, "deals/9/second.jpg", "second.jpg", OcrStatus.DONE));
        // Lenient: the first copy has to succeed, which is the whole point — the sweep only
        // matters once something has already been written.
        lenient().doThrow(new IllegalStateException("S3 is having a day"))
                .when(storage).copy(eq("deals/9/second.jpg"), any());

        assertThatThrownBy(() -> service.createNode(DEAL_ID, copyRequest("Anna Eriksson", 1L)))
                .isInstanceOf(IllegalStateException.class);

        ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        verify(storage).copy(eq("deals/9/first.jpg"), written.capture());
        verify(storage).delete(written.getValue());
    }

    private void stubDocumentsOn(OwnershipNode source, Document... docs) {
        lenient().when(documents.findAllByOwnershipNodeIdAndStatusOrderByCreatedAtDesc(
                source.getId(), DocumentStatus.ACTIVE)).thenReturn(List.of(docs));
    }

    private static Document doc(Long id, String key, String filename, OcrStatus ocr) {
        Document d = new Document();
        ReflectionTestUtils.setField(d, "id", id);
        d.setS3Key(key);
        d.setOriginalFilename(filename);
        d.setContentType("image/jpeg");
        d.setSizeBytes(1234L);
        d.setDocumentType(DocumentType.PASSPORT);
        d.setStatus(DocumentStatus.ACTIVE);
        d.setDealId(9L);
        d.setOcrStatus(ocr);
        return d;
    }

    private static CreateNodeRequest copyRequest(String name, Long sourceNodeId) {
        return JSON.convertValue(Map.of(
                "nodeType", NodeType.INDIVIDUAL,
                "displayName", name,
                "copyDocumentsFromNodeId", sourceNodeId), CreateNodeRequest.class);
    }

    private OwnershipNode node(Long id, NodeType type, String name) {
        OwnershipNode n = new OwnershipNode();
        ReflectionTestUtils.setField(n, "id", id);
        n.setOwnershipStructureId(STRUCTURE_ID);
        n.setNodeType(type);
        n.setDisplayName(name);
        return n;
    }

    private void stubNodes(OwnershipNode... all) {
        Map<Long, OwnershipNode> byId = new HashMap<>();
        for (OwnershipNode n : all) {
            byId.put(n.getId(), n);
            lenient().when(nodes.findById(n.getId())).thenReturn(Optional.of(n));
        }
        // deleteNode loads the whole doomed set in one go, so the fake has to answer by id list
        // as well as one at a time.
        lenient().when(nodes.findAllById(any())).thenAnswer(i -> {
            List<OwnershipNode> found = new ArrayList<>();
            for (Long id : (Iterable<Long>) i.getArgument(0)) {
                if (byId.containsKey(id)) found.add(byId.get(id));
            }
            return found;
        });
    }

    /** parent --owns--> child, as the edge rows the traversal walks. */
    private OwnershipEdge edge(Long parentId, Long childId) {
        OwnershipEdge e = new OwnershipEdge();
        e.setParentNodeId(parentId);
        e.setChildNodeId(childId);
        return e;
    }

    private static BeneficialOwner owner(Long id, Long firmId) {
        BeneficialOwner o = new BeneficialOwner();
        ReflectionTestUtils.setField(o, "id", id);
        o.setRealEstateFirmId(firmId);
        return o;
    }

    /**
     * Requests are built from a map of the fields under test rather than positionally.
     *
     * <p>These records carry twenty-odd optional components and grow with every entity type
     * worked through. A positional constructor call here silently shifts arguments the moment
     * one is inserted, and names the fields nowhere — this reads as what it sets, and goes
     * through the same deserialisation the controller does.
     */
    private static final ObjectMapper JSON = new ObjectMapper();

    private static CreateNodeRequest createRequest(NodeType type, String name) {
        return JSON.convertValue(Map.of("nodeType", type, "displayName", name),
                CreateNodeRequest.class);
    }

    private static UpdateNodeRequest patch(NodeType type, PersonPatch person) {
        Map<String, Object> fields = new HashMap<>();
        if (type != null) fields.put("nodeType", type);
        if (person != null) fields.put("person", person);
        return JSON.convertValue(fields, UpdateNodeRequest.class);
    }

    /** A patch that sets arbitrary named fields — used by the private-company cases. */
    private static UpdateNodeRequest patchOf(Map<String, Object> fields) {
        return JSON.convertValue(fields, UpdateNodeRequest.class);
    }

    /* ---------- deleting a node takes what it holds up, and no more ---------- */

    /**
     * The diamond, and the whole reason this is not a subtree delete. Jane is a shareholder in both
     * Acme and Beta. Removing Acme must leave her in place, because Beta still owns her.
     */
    @Test
    void keepsADescendantThatAnotherBranchStillOwns() {
        OwnershipNode acme = node(2L, NodeType.PRIVATE_COMPANY, "Acme Holdings");
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        stubNodes(acme, jane);
        when(edges.findAllByParentNodeId(2L)).thenReturn(List.of(edge(2L, 4L)));
        lenient().when(edges.findAllByParentNodeId(4L)).thenReturn(List.of());
        // Beta (3L) is not being deleted, so its edge to Jane is what saves her.
        when(edges.findAllByChildNodeId(4L)).thenReturn(List.of(edge(2L, 4L), edge(3L, 4L)));
        lenient().when(edges.findAllByChildNodeId(2L)).thenReturn(List.of());

        List<Long> removed = service.deleteNode(DEAL_ID, 2L, true);

        assertThat(removed).containsExactly(2L);
    }

    /** With nothing else holding it, the descendant goes with its owner. */
    @Test
    void removesADescendantNothingElseOwns() {
        OwnershipNode acme = node(2L, NodeType.PRIVATE_COMPANY, "Acme Holdings");
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        stubNodes(acme, jane);
        when(edges.findAllByParentNodeId(2L)).thenReturn(List.of(edge(2L, 4L)));
        when(edges.findAllByParentNodeId(4L)).thenReturn(List.of());
        when(edges.findAllByChildNodeId(4L)).thenReturn(List.of(edge(2L, 4L)));
        lenient().when(edges.findAllByChildNodeId(2L)).thenReturn(List.of());

        List<Long> removed = service.deleteNode(DEAL_ID, 2L, true);

        assertThat(removed).containsExactlyInAnyOrder(2L, 4L);
    }

    /**
     * Why the release loop has to run to a fixpoint rather than once.
     *
     * <p>Acme(2) owns both Sub(5) and Mid(3), and Mid owns Sub as well. Mid is also owned by
     * Outside(9), which is not being deleted, so Mid is released — and that release is what saves
     * Sub, whose only other parent is Acme.
     *
     * <p>The traversal reaches Sub before Mid, so on a single pass Sub is judged while Mid is still
     * condemned: both its parents look doomed and it is deleted. Only a second pass sees that Mid
     * survived. This test fails if the {@code while (released)} loop is flattened to one sweep.
     */
    @Test
    void rescuingANodeAlsoRescuesWhatItHoldsUp() {
        OwnershipNode acme = node(2L, NodeType.PRIVATE_COMPANY, "Acme Holdings");
        OwnershipNode sub  = node(5L, NodeType.PRIVATE_COMPANY, "Sub Ltd");
        OwnershipNode mid  = node(3L, NodeType.PRIVATE_COMPANY, "Mid Ltd");
        stubNodes(acme, sub, mid);
        // Order matters: Sub enters the set first, so it is also judged first.
        when(edges.findAllByParentNodeId(2L)).thenReturn(List.of(edge(2L, 5L), edge(2L, 3L)));
        when(edges.findAllByParentNodeId(5L)).thenReturn(List.of());
        when(edges.findAllByParentNodeId(3L)).thenReturn(List.of(edge(3L, 5L)));
        when(edges.findAllByChildNodeId(5L)).thenReturn(List.of(edge(2L, 5L), edge(3L, 5L)));
        when(edges.findAllByChildNodeId(3L)).thenReturn(List.of(edge(2L, 3L), edge(9L, 3L)));
        lenient().when(edges.findAllByChildNodeId(2L)).thenReturn(List.of());

        List<Long> removed = service.deleteNode(DEAL_ID, 2L, true);

        assertThat(removed).containsExactly(2L);
    }

    /** A cycle among the doomed nodes terminates rather than spinning, and they all go. */
    @Test
    void handlesACycleAmongTheNodesBeingRemoved() {
        OwnershipNode a = node(2L, NodeType.PRIVATE_COMPANY, "A Ltd");
        OwnershipNode b = node(3L, NodeType.PRIVATE_COMPANY, "B Ltd");
        stubNodes(a, b);
        when(edges.findAllByParentNodeId(2L)).thenReturn(List.of(edge(2L, 3L)));
        when(edges.findAllByParentNodeId(3L)).thenReturn(List.of(edge(3L, 2L)));
        when(edges.findAllByChildNodeId(3L)).thenReturn(List.of(edge(2L, 3L)));
        lenient().when(edges.findAllByChildNodeId(2L)).thenReturn(List.of(edge(3L, 2L)));

        List<Long> removed = service.deleteNode(DEAL_ID, 2L, true);

        assertThat(removed).containsExactlyInAnyOrder(2L, 3L);
    }

    /** The person behind a cascaded individual is cleaned up, not only the one named in the call. */
    @Test
    void removesThePersonBehindACascadedIndividual() {
        OwnershipNode acme = node(2L, NodeType.PRIVATE_COMPANY, "Acme Holdings");
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        jane.setBeneficialOwnerId(500L);
        stubNodes(acme, jane);
        when(edges.findAllByParentNodeId(2L)).thenReturn(List.of(edge(2L, 4L)));
        when(edges.findAllByParentNodeId(4L)).thenReturn(List.of());
        when(edges.findAllByChildNodeId(4L)).thenReturn(List.of(edge(2L, 4L)));
        lenient().when(edges.findAllByChildNodeId(2L)).thenReturn(List.of());
        when(ownerLinks.findAllByDealIdOrderByCreatedAtAsc(DEAL_ID))
                .thenReturn(List.of(new DealBeneficialOwner(DEAL_ID, 500L, null)));
        when(ownerLinks.countByBeneficialOwnerId(500L)).thenReturn(0L);

        service.deleteNode(DEAL_ID, 2L, true);

        verify(owners).deleteById(500L);
    }

    /** The root pointer is cleared when a cascaded descendant was the root, not only the target. */
    @Test
    void clearsTheRootPointerWhenACascadedNodeWasTheRoot() {
        OwnershipStructure structure = new OwnershipStructure();
        ReflectionTestUtils.setField(structure, "id", STRUCTURE_ID);
        structure.setDealId(DEAL_ID);
        structure.setRootNodeId(4L);
        when(structures.findById(STRUCTURE_ID)).thenReturn(Optional.of(structure));

        OwnershipNode acme = node(2L, NodeType.PRIVATE_COMPANY, "Acme Holdings");
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        stubNodes(acme, jane);
        when(edges.findAllByParentNodeId(2L)).thenReturn(List.of(edge(2L, 4L)));
        when(edges.findAllByParentNodeId(4L)).thenReturn(List.of());
        when(edges.findAllByChildNodeId(4L)).thenReturn(List.of(edge(2L, 4L)));
        lenient().when(edges.findAllByChildNodeId(2L)).thenReturn(List.of());

        service.deleteNode(DEAL_ID, 2L, true);

        assertThat(structure.getRootNodeId()).isNull();
    }

    /**
     * The stored file goes when its node does. Postgres hard-deletes the document row through the
     * ON DELETE CASCADE, so nothing else would ever empty the bucket.
     */
    @Test
    void removesTheStoredFilesBehindDocumentsOnADeletedNode() {
        OwnershipNode acme = node(2L, NodeType.PRIVATE_COMPANY, "Acme Holdings");
        stubNodes(acme);
        when(edges.findAllByParentNodeId(2L)).thenReturn(List.of());
        lenient().when(edges.findAllByChildNodeId(2L)).thenReturn(List.of());

        nz.amldock.document.Document doc = new nz.amldock.document.Document();
        doc.setS3Key("deals/1/nodes/2/certificate.pdf");
        doc.setOwnershipNodeId(2L);
        when(documents.findAllByOwnershipNodeIdIn(any())).thenReturn(List.of(doc));

        service.deleteNode(DEAL_ID, 2L, true);

        verify(storage).delete("deals/1/nodes/2/certificate.pdf");
    }

    /**
     * C-09. A signed-off version shares the stored file, so deleting the node later must leave it
     * for that version to still produce. The live row goes either way (ON DELETE CASCADE).
     */
    @Test
    void keepsTheStoredFileWhileAPastVersionStillRefersToIt() {
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        stubNodes(jane);
        when(edges.findAllByParentNodeId(4L)).thenReturn(List.of());
        lenient().when(edges.findAllByChildNodeId(4L)).thenReturn(List.of());

        nz.amldock.document.Document signedOff = new nz.amldock.document.Document();
        ReflectionTestUtils.setField(signedOff, "id", 70L);
        signedOff.setS3Key("deals/1/nodes/4/passport.pdf");
        signedOff.setOwnershipNodeId(4L);
        nz.amldock.document.Document since = new nz.amldock.document.Document();
        ReflectionTestUtils.setField(since, "id", 71L);
        since.setS3Key("deals/1/nodes/4/added-later.pdf");
        since.setOwnershipNodeId(4L);
        when(documents.findAllByOwnershipNodeIdIn(any())).thenReturn(List.of(signedOff, since));
        when(versionDocuments.existsBySourceDocumentId(70L)).thenReturn(true);
        when(versionDocuments.existsBySourceDocumentId(71L)).thenReturn(false);

        service.deleteNode(DEAL_ID, 4L, true);

        verify(storage, never()).delete("deals/1/nodes/4/passport.pdf");
        verify(storage).delete("deals/1/nodes/4/added-later.pdf");
        // Both removals are still on the trail: the document left the live deal either way.
        verify(audit, times(2)).record(eq(nz.amldock.audit.AuditAction.DOCUMENT_DELETED), eq("Document"),
                anyLong(), any());
    }

    /** Once for the whole cascade, not once per node. */
    @Test
    void recomputesTheDealsRiskOnceForTheWholeCascade() {
        OwnershipNode acme = node(2L, NodeType.PRIVATE_COMPANY, "Acme Holdings");
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        stubNodes(acme, jane);
        when(edges.findAllByParentNodeId(2L)).thenReturn(List.of(edge(2L, 4L)));
        when(edges.findAllByParentNodeId(4L)).thenReturn(List.of());
        when(edges.findAllByChildNodeId(4L)).thenReturn(List.of(edge(2L, 4L)));
        lenient().when(edges.findAllByChildNodeId(2L)).thenReturn(List.of());

        service.deleteNode(DEAL_ID, 2L, true);

        verify(risk, times(1)).recomputeFor(DEAL_ID);
    }

    /* ---------- granting a verification ---------- */

    /* ---------- writes honour the deal's edit lock (security audit C-15) ---------- */

    @Test
    void aSignedOffDealsStructureCannotBeChanged() {
        // The real edit rule, not the mock's silence: this is the rule under test.
        org.mockito.Mockito.doCallRealMethod().when(lifecycle).assertEditable(any(), any(), any());
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        lenient().when(nodes.findById(4L)).thenReturn(Optional.of(jane));

        for (DealStatus s : java.util.EnumSet.of(DealStatus.VERIFIED, DealStatus.CLOSED)) {
            deal.setStatus(s);
            assertLocked(() -> service.verifyNode(DEAL_ID, 4L,
                    new VerifyNodeRequest(NodeVerificationStatus.VERIFIED, null)));
            assertLocked(() -> service.createEdge(DEAL_ID, new CreateEdgeRequest(2L, 4L, null, EdgeRole.SHAREHOLDER)));
            assertLocked(() -> service.deleteNode(DEAL_ID, 4L, false));
            assertLocked(() -> service.deleteEdge(DEAL_ID, 9L));
            assertLocked(() -> service.setRoot(DEAL_ID, 4L));
        }
        assertThat(jane.getVerificationStatus()).isNotEqualTo(NodeVerificationStatus.VERIFIED);
        verify(nodes, never()).save(any());
        verify(edges, never()).save(any());
    }

    @Test
    void aDealUnderReviewCanStillBeWorked() {
        org.mockito.Mockito.doCallRealMethod().when(lifecycle).assertEditable(any(), any(), any());
        deal.setStatus(DealStatus.REVIEW);
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        stubNodes(jane);
        when(users.findById(7L)).thenReturn(Optional.of(user(7L, "Olivia Officer")));

        service.verifyNode(DEAL_ID, 4L, new VerifyNodeRequest(NodeVerificationStatus.VERIFIED, null));

        assertThat(jane.getVerificationStatus()).isEqualTo(NodeVerificationStatus.VERIFIED);
    }

    @Test
    void rootStillDeletesOnASignedOffDealOnReadScope() {
        // ROOT belongs to no firm, so the edit rule could never admit it; it keeps the same
        // exemption DocumentService.delete gives it.
        deal.setStatus(DealStatus.VERIFIED);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new UserPrincipal(1L, "root@amldock.com", "Root", Role.ROOT, null, null, true), null, List.of()));
        OwnershipEdge e = edge(2L, 4L);
        ReflectionTestUtils.setField(e, "id", 9L);
        when(edges.findById(9L)).thenReturn(Optional.of(e));
        stubNodes(node(2L, NodeType.PRIVATE_COMPANY, "Holdings"), node(4L, NodeType.INDIVIDUAL, "Jane Smith"));

        service.deleteEdge(DEAL_ID, 9L);

        verify(lifecycle, never()).assertEditable(any(), any(), any());
        verify(lifecycle).assertCanRead(any(), any(), any());
        verify(risk).recomputeFor(DEAL_ID);
    }

    /* ---------- the purchaser's side ---------- */

    static final Long PURCHASER_STRUCTURE_ID = 21L;

    /** The purchaser's structure, already on the deal. */
    private OwnershipStructure stubPurchaserStructure() {
        OwnershipStructure p = new OwnershipStructure();
        ReflectionTestUtils.setField(p, "id", PURCHASER_STRUCTURE_ID);
        p.setDealId(DEAL_ID);
        p.setSide(StructureSide.PURCHASER);
        lenient().when(structures.findByDealIdAndSide(DEAL_ID, StructureSide.PURCHASER)).thenReturn(Optional.of(p));
        lenient().when(structures.findById(PURCHASER_STRUCTURE_ID)).thenReturn(Optional.of(p));
        return p;
    }

    private void closeDeal(DealStatus status, Boolean sold) {
        // The real rules, not the mock's silence. Lenient: not every case reaches both.
        lenient().doCallRealMethod().when(lifecycle).assertEditable(any(), any(), any());
        lenient().doCallRealMethod().when(lifecycle).assertCounterpartyEditable(any(), any(), any());
        deal.setStatus(status);
        deal.setPropertySold(sold);
    }

    @Test
    void thePurchaserIsRecordedOnADealClosedAsSold() {
        closeDeal(DealStatus.CLOSED, true);
        when(structures.findByDealIdAndSide(DEAL_ID, StructureSide.PURCHASER)).thenReturn(Optional.empty());
        when(structures.save(any())).thenAnswer(i -> {
            OwnershipStructure s = i.getArgument(0);
            ReflectionTestUtils.setField(s, "id", PURCHASER_STRUCTURE_ID);
            return s;
        });

        NodeDto created = service.createNode(DEAL_ID, StructureSide.PURCHASER,
                createRequest(NodeType.PRIVATE_COMPANY, "Buyer Holdings"));

        ArgumentCaptor<OwnershipStructure> made = ArgumentCaptor.forClass(OwnershipStructure.class);
        verify(structures).save(made.capture());
        assertThat(made.getValue().getSide()).isEqualTo(StructureSide.PURCHASER);
        assertThat(created.ownershipStructureId()).isEqualTo(PURCHASER_STRUCTURE_ID);
        // The purchaser never feeds the deal's rating.
        verify(risk, never()).recomputeFor(any());
    }

    @Test
    void thePurchaserIsShutUnlessTheDealIsClosedAsSold() {
        stubPurchaserStructure();
        record State(DealStatus status, Boolean sold) {}
        for (State st : List.of(new State(DealStatus.CLOSED, false), new State(DealStatus.CLOSED, null),
                new State(DealStatus.VERIFIED, true), new State(DealStatus.REVIEW, null))) {
            closeDeal(st.status(), st.sold());
            assertThatThrownBy(() -> service.createNode(DEAL_ID, StructureSide.PURCHASER,
                    createRequest(NodeType.INDIVIDUAL, "Bea Buyer")))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("closed as sold");
        }
        verify(nodes, never()).save(any());
    }

    @Test
    void aPurchaserOwnerIsWorkedOnAClosedDeal() {
        closeDeal(DealStatus.CLOSED, true);
        stubPurchaserStructure();
        OwnershipNode bea = node(6L, NodeType.INDIVIDUAL, "Bea Buyer");
        bea.setOwnershipStructureId(PURCHASER_STRUCTURE_ID);
        stubNodes(bea);

        service.verifyNode(DEAL_ID, 6L, new VerifyNodeRequest(NodeVerificationStatus.VERIFIED, null));

        assertThat(bea.getVerificationStatus()).isEqualTo(NodeVerificationStatus.VERIFIED);
    }

    @Test
    void theVendorStaysLockedWhileThePurchaserIsOpen() {
        closeDeal(DealStatus.CLOSED, true);
        stubPurchaserStructure();
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        stubNodes(jane);

        // The deal is open on the purchaser's side, so the first gate lets the request in; the
        // node is the vendor's, and the vendor's rule turns it away.
        assertLocked(() -> service.verifyNode(DEAL_ID, 4L,
                new VerifyNodeRequest(NodeVerificationStatus.VERIFIED, null)));
        assertLocked(() -> service.createNode(DEAL_ID, createRequest(NodeType.INDIVIDUAL, "Someone")));
        assertThat(jane.getVerificationStatus()).isNotEqualTo(NodeVerificationStatus.VERIFIED);
    }

    @Test
    void aRequestForOneSideCannotReachTheOthersOwners() {
        closeDeal(DealStatus.CLOSED, true);
        stubPurchaserStructure();
        stubNodes(node(4L, NodeType.PRIVATE_COMPANY, "Vendor Co"));

        assertThatThrownBy(() -> service.setRoot(DEAL_ID, StructureSide.PURCHASER, 4L))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("purchaser's structure");
    }

    /* ---------- a purchase: the purchaser is the client ---------- */

    @Test
    void onAPurchaseTheClientsOwnersGoOnThePurchasersStructure() {
        deal.setTransactionType(nz.amldock.deal.TransactionType.PURCHASE);
        when(structures.findByDealIdAndSide(DEAL_ID, StructureSide.PURCHASER)).thenReturn(Optional.empty());
        when(structures.save(any())).thenAnswer(i -> {
            OwnershipStructure s = i.getArgument(0);
            ReflectionTestUtils.setField(s, "id", PURCHASER_STRUCTURE_ID);
            return s;
        });

        // No side named: the client's, which on a purchase is the purchaser's.
        service.createNode(DEAL_ID, null, createRequest(NodeType.PRIVATE_COMPANY, "Buyer Holdings"));

        ArgumentCaptor<OwnershipStructure> made = ArgumentCaptor.forClass(OwnershipStructure.class);
        verify(structures).save(made.capture());
        assertThat(made.getValue().getSide()).isEqualTo(StructureSide.PURCHASER);
        // The client's owners feed the deal's rating.
        verify(risk).recomputeFor(DEAL_ID);
    }

    @Test
    void onAPurchaseTheVendorIsShutUntilTheDealIsClosedAsPurchased() {
        deal.setTransactionType(nz.amldock.deal.TransactionType.PURCHASE);
        closeDeal(DealStatus.REVIEW, null);

        assertThatThrownBy(() -> service.createNode(DEAL_ID, StructureSide.VENDOR,
                createRequest(NodeType.INDIVIDUAL, "Val Vendor")))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("The vendor can only be recorded on a deal closed as purchased");
        verify(nodes, never()).save(any());
    }

    private static void assertLocked(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(BadRequestException.class).hasMessageContaining("cannot be edited");
    }

    @Test
    void verifyingStampsTheOutcomeAndTheCallerAgainstTheNode() {
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        stubNodes(jane);
        when(users.findById(7L)).thenReturn(Optional.of(user(7L, "Olivia Officer")));

        NodeDto dto = service.verifyNode(DEAL_ID, 4L,
                new VerifyNodeRequest(NodeVerificationStatus.VERIFIED, null));

        assertThat(jane.getVerificationStatus()).isEqualTo(NodeVerificationStatus.VERIFIED);
        assertThat(jane.getVerifiedByUserId()).isEqualTo(7L);
        assertThat(jane.getVerifiedAt()).isNotNull();
        // The byline is a name. An email identifies an account; the reviewer is asking who.
        assertThat(dto.verifiedByName()).isEqualTo("Olivia Officer");
        assertThat(dto.verifiedAt()).isEqualTo(jane.getVerifiedAt());
    }

    @Test
    void anExceptionKeepsTheReasonItWasGrantedFor() {
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        stubNodes(jane);
        lenient().when(users.findById(7L)).thenReturn(Optional.of(user(7L, "Olivia Officer")));

        service.verifyNode(DEAL_ID, 4L, new VerifyNodeRequest(
                NodeVerificationStatus.VERIFIED_WITH_EXCEPTION, "  Passport expired, deed sighted  "));

        assertThat(jane.getVerificationStatus())
                .isEqualTo(NodeVerificationStatus.VERIFIED_WITH_EXCEPTION);
        assertThat(jane.getVerificationNotes()).isEqualTo("Passport expired, deed sighted");
    }

    @Test
    void anExceptionWithNoReasonIsRefused() {
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        stubNodes(jane);

        assertThatThrownBy(() -> service.verifyNode(DEAL_ID, 4L,
                new VerifyNodeRequest(NodeVerificationStatus.VERIFIED_WITH_EXCEPTION, null)))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("reason is required");

        assertThat(jane.getVerifiedAt()).isNull();
    }

    @Test
    void anExceptionWhoseReasonIsOnlyWhitespaceIsRefused() {
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        stubNodes(jane);

        assertThatThrownBy(() -> service.verifyNode(DEAL_ID, 4L,
                new VerifyNodeRequest(NodeVerificationStatus.VERIFIED_WITH_EXCEPTION, "   ")))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("reason is required");
    }

    @Test
    void verifyingOutrightClearsTheReasonAnEarlierExceptionLeftBehind() {
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        jane.setVerificationStatus(NodeVerificationStatus.VERIFIED_WITH_EXCEPTION);
        jane.setVerificationNotes("Passport expired, deed sighted");
        stubNodes(jane);
        lenient().when(users.findById(7L)).thenReturn(Optional.of(user(7L, "Olivia Officer")));

        service.verifyNode(DEAL_ID, 4L,
                new VerifyNodeRequest(NodeVerificationStatus.VERIFIED, null));

        assertThat(jane.getVerificationStatus()).isEqualTo(NodeVerificationStatus.VERIFIED);
        // Left behind, this would sit under a clean verification looking like its justification.
        assertThat(jane.getVerificationNotes()).isNull();
    }

    @Test
    void theUnverifiedStatesCannotBeGrantedThroughTheVerifyVerb() {
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        stubNodes(jane);

        for (NodeVerificationStatus bad : List.of(NodeVerificationStatus.NOT_STARTED,
                NodeVerificationStatus.IN_PROGRESS, NodeVerificationStatus.FAILED)) {
            assertThatThrownBy(() -> service.verifyNode(DEAL_ID, 4L,
                    new VerifyNodeRequest(bad, null)))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("VERIFIED");
        }
    }

    @Test
    void aVerificationLeavesTheDealsRiskAlone() {
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        stubNodes(jane);
        lenient().when(users.findById(7L)).thenReturn(Optional.of(user(7L, "Olivia Officer")));

        service.verifyNode(DEAL_ID, 4L,
                new VerifyNodeRequest(NodeVerificationStatus.VERIFIED, null));

        // Verification is evidence that the answers are true, not one of the answers.
        verify(risk, never()).recomputeFor(any());
    }

    @Test
    void aVerificationSurvivesTheAccountThatGrantedItGoingAway() {
        OwnershipNode jane = node(4L, NodeType.INDIVIDUAL, "Jane Smith");
        stubNodes(jane);
        when(users.findById(7L)).thenReturn(Optional.empty());

        NodeDto dto = service.verifyNode(DEAL_ID, 4L,
                new VerifyNodeRequest(NodeVerificationStatus.VERIFIED, null));

        // No FK, so the decision outlives the account. A byline that cannot be resolved is
        // simply not shown - it is not an error.
        assertThat(jane.getVerifiedByUserId()).isEqualTo(7L);
        assertThat(dto.verifiedByName()).isNull();
    }

    private nz.amldock.user.User user(Long id, String fullName) {
        nz.amldock.user.User u = new nz.amldock.user.User();
        ReflectionTestUtils.setField(u, "id", id);
        u.setFullName(fullName);
        return u;
    }
}
