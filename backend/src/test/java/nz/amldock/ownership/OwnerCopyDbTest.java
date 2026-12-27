package nz.amldock.ownership;

import com.fasterxml.jackson.databind.ObjectMapper;
import nz.amldock.client.dto.ClientInput;
import nz.amldock.common.exception.ApiException;
import nz.amldock.deal.Deal;
import nz.amldock.deal.DealRepository;
import nz.amldock.deal.DealService;
import nz.amldock.deal.DealStatus;
import nz.amldock.deal.TransactionType;
import nz.amldock.deal.dto.CreateDealRequest;
import nz.amldock.deal.version.DealVersionService;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.email.EmailService;
import nz.amldock.firm.FirmPublicIds;
import nz.amldock.individual.IndividualDetailDto;
import nz.amldock.individual.IndividualQuery;
import nz.amldock.individual.IndividualRowDto;
import nz.amldock.individual.IndividualService;
import nz.amldock.common.web.PageRequests;
import nz.amldock.ownership.dto.CreateEdgeRequest;
import nz.amldock.ownership.dto.CreateNodeRequest;
import nz.amldock.ownership.dto.NodeDto;
import nz.amldock.property.dto.PropertyInput;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Copying an owner, and everyone beneath it, from one of the firm's deals onto another, against
 * the real schema: the triggers that stamp each owner with its firm only exist there.
 *
 * <p>The source structure is a company owning an individual (60%, shareholder) and a trust (40%),
 * the trust having an individual trustee and its deed on file.
 */
@SpringBootTest(properties = "JWT_SECRET=test-only-secret-test-only-secret-0123456789")
@ActiveProfiles("dev")
class OwnerCopyDbTest {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    @Autowired DealService deals;
    @Autowired OwnershipService ownership;
    @Autowired IndividualService individuals;
    @Autowired VerificationTrailService trails;
    @Autowired DealRepository dealRows;
    @Autowired DealVersionService versions;
    @Autowired NamedParameterJdbcTemplate jdbc;
    @MockBean FileStorageService storage;
    @MockBean EmailService email;

    final List<Long> firms = new java.util.ArrayList<>();
    Long firm;
    Long branch;
    Long officer;
    Long sourceDeal;
    Long targetDeal;
    NodeDto company;
    NodeDto jane;
    NodeDto trust;
    NodeDto tom;
    Long deed;

    @BeforeEach
    void setUp() {
        firm = newFirm();
        branch = newBranch(firm);
        officer = signInOfficer(firm);

        sourceDeal = newDeal();
        targetDeal = newDeal();

        company = ownership.createNode(sourceDeal, null, node(NodeType.PRIVATE_COMPANY, "Marsh Holdings Ltd",
                Map.of("companyNumber", "1234567", "jurisdictionCountry", "NZ")));
        jane = ownership.createNode(sourceDeal, null, node(NodeType.INDIVIDUAL, "Jane Marsh",
                Map.of("person", Map.of("email", "jane@example.invalid", "occupation", "Architect"))));
        trust = ownership.createNode(sourceDeal, null, node(NodeType.TRUST, "Marsh Family Trust",
                Map.of("trustName", "Marsh Family Trust")));
        tom = ownership.createNode(sourceDeal, null, node(NodeType.INDIVIDUAL, "Tom Marsh", Map.of()));
        ownership.createEdge(sourceDeal, new CreateEdgeRequest(company.id(), jane.id(), new BigDecimal("60"), EdgeRole.SHAREHOLDER));
        ownership.createEdge(sourceDeal, new CreateEdgeRequest(company.id(), trust.id(), new BigDecimal("40"), EdgeRole.SHAREHOLDER));
        ownership.createEdge(sourceDeal, new CreateEdgeRequest(trust.id(), tom.id(), null, EdgeRole.TRUSTEE));

        jdbc.update("UPDATE ownership_node SET verification_status = 'VERIFIED' WHERE id = :n", Map.of("n", jane.id()));
        deed = jdbc.queryForObject("INSERT INTO document (s3_key, original_filename, content_type, size_bytes,"
                + " document_type, uploaded_by_user_id, deal_id, ownership_node_id, status)"
                + " VALUES ('deals/x/deed.pdf', 'deed.pdf', 'application/pdf', 100, 'OTHER', :u, :d, :n, 'ACTIVE')"
                + " RETURNING id", Map.of("u", officer, "d", sourceDeal, "n", trust.id()), Long.class);
        jdbc.update("UPDATE ownership_node SET trust_deed_document_id = :doc WHERE id = :n",
                Map.of("doc", deed, "n", trust.id()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        for (Long f : firms) {
            Map<String, Object> p = Map.of("f", f);
            String dealsOfFirm = "SELECT d.id FROM deal d JOIN firm_branch b ON b.id = d.firm_branch_id"
                    + " WHERE b.real_estate_firm_id = :f";
            jdbc.update("UPDATE ownership_node SET trust_deed_document_id = NULL WHERE real_estate_firm_id = :f", p);
            jdbc.update("DELETE FROM document WHERE deal_id IN (" + dealsOfFirm + ")", p);
            jdbc.update("DELETE FROM ownership_edge WHERE parent_node_id IN"
                    + " (SELECT id FROM ownership_node WHERE real_estate_firm_id = :f)", p);
            jdbc.update("DELETE FROM ownership_node WHERE real_estate_firm_id = :f", p);
            jdbc.update("DELETE FROM ownership_structure WHERE deal_id IN (" + dealsOfFirm + ")", p);
            List<Long> props = jdbc.queryForList("SELECT property_id FROM deal WHERE id IN (" + dealsOfFirm + ")", p, Long.class);
            List<Long> clients = jdbc.queryForList("SELECT client_id FROM deal WHERE id IN (" + dealsOfFirm + ")", p, Long.class);
            jdbc.update("DELETE FROM deal WHERE id IN (" + dealsOfFirm + ")", p);
            if (!props.isEmpty()) jdbc.update("DELETE FROM property WHERE id IN (:ids)", Map.of("ids", props));
            if (!clients.isEmpty()) jdbc.update("DELETE FROM client WHERE id IN (:ids)", Map.of("ids", clients));
            jdbc.update("DELETE FROM beneficial_owner WHERE real_estate_firm_id = :f", p);
            jdbc.update("DELETE FROM firm_membership WHERE real_estate_firm_id = :f", p);
            jdbc.update("DELETE FROM app_user WHERE real_estate_firm_id = :f", p);
            jdbc.update("DELETE FROM firm_branch WHERE real_estate_firm_id = :f", p);
            jdbc.update("DELETE FROM real_estate_firm WHERE id = :f", p);
        }
    }

    @Test
    void anEntityIsCopiedWithEveryoneBeneathItAndHowTheyHoldOneAnother() {
        OwnershipService.CopiedOwner copied = ownership.copyOwner(targetDeal, null, company.id());

        assertThat(copied.ownersBeneath()).isEqualTo(3);
        assertThat(copied.node().displayName()).isEqualTo("Marsh Holdings Ltd");
        assertThat(copied.node().id()).isNotEqualTo(company.id());

        List<Map<String, Object>> copies = nodesOn(targetDeal);
        assertThat(copies).extracting(r -> r.get("display_name"))
                .containsExactlyInAnyOrder("Marsh Holdings Ltd", "Jane Marsh", "Marsh Family Trust", "Tom Marsh");
        Map<String, Map<String, Object>> byName = new HashMap<>();
        copies.forEach(r -> byName.put((String) r.get("display_name"), r));

        // The same company to the firm: each copy carries its source's identity.
        assertThat(byName.get("Marsh Holdings Ltd").get("identity_key")).isEqualTo(identityOf(company.id()));
        assertThat(byName.get("Jane Marsh").get("identity_key")).isEqualTo(identityOf(jane.id()));
        assertThat(byName.get("Marsh Holdings Ltd").get("company_number")).isEqualTo("1234567");
        assertThat(byName.get("Jane Marsh").get("verification_status")).isEqualTo("VERIFIED");

        // How they hold one another: the same shares and roles, between the copies.
        List<Map<String, Object>> edges = jdbc.queryForList(
                "SELECT p.display_name AS parent, c.display_name AS child, e.percentage, e.role"
                        + " FROM ownership_edge e JOIN ownership_node p ON p.id = e.parent_node_id"
                        + " JOIN ownership_node c ON c.id = e.child_node_id"
                        + " JOIN ownership_structure s ON s.id = p.ownership_structure_id WHERE s.deal_id = :d",
                Map.of("d", targetDeal));
        assertThat(edges).hasSize(3);
        assertThat(edges).anySatisfy(e -> {
            assertThat(e.get("parent")).isEqualTo("Marsh Holdings Ltd");
            assertThat(e.get("child")).isEqualTo("Jane Marsh");
            assertThat((BigDecimal) e.get("percentage")).isEqualByComparingTo("60");
            assertThat(e.get("role")).isEqualTo("SHAREHOLDER");
        });
        assertThat(edges).anySatisfy(e -> {
            assertThat(e.get("parent")).isEqualTo("Marsh Family Trust");
            assertThat(e.get("child")).isEqualTo("Tom Marsh");
            assertThat(e.get("role")).isEqualTo("TRUSTEE");
        });
    }

    @Test
    void individualsGetTheirOwnPersonRecordWithTheSameDetails() {
        ownership.copyOwner(targetDeal, null, company.id());

        Map<String, Object> copy = jdbc.queryForMap("SELECT n.beneficial_owner_id, bo.email, bo.occupation"
                + " FROM ownership_node n JOIN ownership_structure s ON s.id = n.ownership_structure_id"
                + " JOIN beneficial_owner bo ON bo.id = n.beneficial_owner_id"
                + " WHERE s.deal_id = :d AND n.display_name = 'Jane Marsh'", Map.of("d", targetDeal));
        Long sourcePerson = jdbc.queryForObject("SELECT beneficial_owner_id FROM ownership_node WHERE id = :n",
                Map.of("n", jane.id()), Long.class);
        assertThat(copy.get("beneficial_owner_id")).isNotEqualTo(sourcePerson);
        assertThat(copy.get("email")).isEqualTo("jane@example.invalid");
        assertThat(copy.get("occupation")).isEqualTo("Architect");
    }

    @Test
    void theTrustDeedPointsAtItsOwnCopyOfTheDocument() {
        ownership.copyOwner(targetDeal, null, company.id());

        Map<String, Object> copiedTrust = jdbc.queryForMap("SELECT n.id, n.trust_deed_document_id"
                + " FROM ownership_node n JOIN ownership_structure s ON s.id = n.ownership_structure_id"
                + " WHERE s.deal_id = :d AND n.node_type = 'TRUST'", Map.of("d", targetDeal));
        Long copiedDeed = (Long) copiedTrust.get("trust_deed_document_id");
        assertThat(copiedDeed).isNotNull().isNotEqualTo(deed);
        Map<String, Object> doc = jdbc.queryForMap("SELECT deal_id, ownership_node_id, original_filename FROM document"
                + " WHERE id = :id", Map.of("id", copiedDeed));
        assertThat(doc.get("deal_id")).isEqualTo(targetDeal);
        assertThat(doc.get("ownership_node_id")).isEqualTo(copiedTrust.get("id"));
        assertThat(doc.get("original_filename")).isEqualTo("deed.pdf");
    }

    @Test
    void anotherFirmsOwnerCannotBeCopied() {
        Long otherFirm = newFirm();
        newBranch(otherFirm);
        signInOfficer(otherFirm);
        Long theirDeal = newDeal(otherFirm);
        NodeDto theirs = ownership.createNode(theirDeal, null, node(NodeType.TRUST, "Their Trust", Map.of()));

        signIn(officer, firm);
        assertThatThrownBy(() -> ownership.copyOwner(targetDeal, null, theirs.id()))
                .isInstanceOf(ApiException.class);
        assertThat(nodesOn(targetDeal)).isEmpty();
    }

    @Test
    void thePickerFindsOwnersOfOneTypeAndListsWhoIsBeneathThem() {
        var trusts = individuals.list(new IndividualQuery.Filter(firm, null, false, "Marsh", null, null, NodeType.TRUST),
                PageRequests.of(0, 25));
        assertThat(trusts.items()).extracting(r -> r.displayName()).containsExactly("Marsh Family Trust");

        IndividualDetailDto detail = individuals.detail(company.id());
        assertThat(detail.nodeType()).isEqualTo(NodeType.PRIVATE_COMPANY);
        assertThat(detail.entity().companyNumber()).isEqualTo("1234567");
        assertThat(detail.beneath()).extracting(OwnershipSubtree.Line::displayName)
                .containsExactly("Jane Marsh", "Marsh Family Trust", "Tom Marsh");
        assertThat(detail.beneath()).extracting(OwnershipSubtree.Line::depth).containsExactly(1, 1, 2);
        assertThat(detail.documentsBeneath()).isEqualTo(1);    // the trust deed
    }

    /* ---------- owners only an older verified version still has ---------- */

    /** The registers are read by branch; the picker is not: an owner is on file for the firm. */
    @Test
    void anOfficerFindsAnOwnerOnAnotherBranchsDeal() {
        ownership.createNode(sourceDeal, null, node(NodeType.INDIVIDUAL, "Wiremu Tahi", Map.of()));
        jdbc.update("UPDATE firm_branch SET name = 'Newmarket' WHERE id = :b", Map.of("b", branch));   // names are unique in a firm
        jdbc.update("UPDATE deal SET firm_branch_id = :b WHERE id = :d", Map.of("b", newBranch(firm), "d", sourceDeal));

        assertThat(pick(NodeType.INDIVIDUAL, "wiremu")).hasSize(1);
    }

    @Test
    void anOwnerRemovedAfterAReopenIsFoundInTheVersionThatHadThem() {
        verifyAndReopen(sourceDeal);
        ownership.deleteNode(sourceDeal, tom.id(), true);

        // The Beneficial Owners register keeps them too, in its own order (BeneficialOwnersRegisterDbTest).
        assertThat(registerNames(NodeType.INDIVIDUAL, "Marsh")).containsExactlyInAnyOrder("Jane Marsh", "Tom Marsh");
        List<IndividualRowDto> found = pick(NodeType.INDIVIDUAL, "Marsh");
        assertThat(found).extracting(IndividualRowDto::displayName).containsExactly("Jane Marsh", "Tom Marsh");
        assertThat(found.get(0).versionNodeId()).isNull();
        assertThat(found.get(1).versionNodeId()).isNotNull();
        assertThat(found.get(1).versionNo()).isEqualTo(1);
        assertThat(found.get(1).propertyAddress()).contains("12 Queen St");
        assertThat(pick(NodeType.TRUST, "Tom")).isEmpty();
    }

    @Test
    void anUnchangedOwnerIsListedOnceHoweverManyVersionsHoldThem() {
        verifyAndReopen(sourceDeal);
        verifyAndReopen(sourceDeal);

        List<IndividualRowDto> found = pick(NodeType.INDIVIDUAL, "Marsh");
        assertThat(found).extracting(IndividualRowDto::displayName)
                .containsExactlyInAnyOrder("Jane Marsh", "Tom Marsh");
        assertThat(found).allSatisfy(r -> assertThat(r.versionNodeId()).isNull());
    }

    @Test
    void aRemovedOwnerComesOnceFromTheNewestVersionThatHadThem() {
        verifyAndReopen(sourceDeal);
        verifyAndReopen(sourceDeal);
        ownership.deleteNode(sourceDeal, tom.id(), true);
        verifyAndReopen(sourceDeal);

        assertThat(pick(NodeType.INDIVIDUAL, "Tom Marsh")).singleElement()
                .satisfies(r -> assertThat(r.versionNo()).isEqualTo(2));
    }

    @Test
    void aRenamedOwnerIsFoundByEitherName() {
        verifyAndReopen(sourceDeal);
        jdbc.update("UPDATE ownership_node SET display_name = 'Jane Whitcombe' WHERE id = :n", Map.of("n", jane.id()));

        assertThat(pick(NodeType.INDIVIDUAL, "Whitcombe")).singleElement()
                .satisfies(r -> assertThat(r.versionNodeId()).isNull());
        assertThat(pick(NodeType.INDIVIDUAL, "jane marsh")).singleElement()
                .satisfies(r -> assertThat(r.versionNo()).isEqualTo(1));
    }

    @Test
    void anOwnerRemovedAndAddedBackIsListedOnce() {
        verifyAndReopen(sourceDeal);
        ownership.deleteNode(sourceDeal, tom.id(), true);
        ownership.createNode(sourceDeal, null, node(NodeType.INDIVIDUAL, "tom marsh", Map.of()));

        assertThat(pick(NodeType.INDIVIDUAL, "Tom Marsh")).singleElement()
                .satisfies(r -> assertThat(r.versionNodeId()).isNull());
    }

    @Test
    void theDealBeingAddedToDoesNotOfferItsOwnOwners() {
        ownership.createNode(targetDeal, null, node(NodeType.INDIVIDUAL, "Tom Marsh", Map.of()));
        // The other party's side of the same deal counts as on it too.
        Long otherSide = jdbc.queryForObject("INSERT INTO ownership_structure (deal_id, side)"
                + " VALUES (:d, 'PURCHASER') RETURNING id", Map.of("d", sourceDeal), Long.class);
        jdbc.update("INSERT INTO ownership_node (ownership_structure_id, node_type, display_name)"
                + " VALUES (:s, 'INDIVIDUAL', 'Pat Marsh')", Map.of("s", otherSide));

        assertThat(pick(NodeType.INDIVIDUAL, "Marsh")).hasSize(4);
        assertThat(pickFor(sourceDeal, "Marsh")).singleElement()
                .satisfies(r -> assertThat(r.nodeId()).isNotEqualTo(tom.id()));
        assertThat(pickFor(targetDeal, "Marsh")).extracting(IndividualRowDto::displayName)
                .containsExactlyInAnyOrder("Jane Marsh", "Tom Marsh", "Pat Marsh");
    }

    @Test
    void someoneRemovedFromTheDealIsOfferedUntilTheyAreAddedBack() {
        verifyAndReopen(sourceDeal);
        ownership.deleteNode(sourceDeal, tom.id(), true);

        List<IndividualRowDto> found = pickFor(sourceDeal, "Marsh");
        assertThat(found).singleElement().satisfies(r -> {
            assertThat(r.displayName()).isEqualTo("Tom Marsh");
            assertThat(r.versionNo()).isEqualTo(1);
        });

        NodeDto back = ownership.copyPastOwner(sourceDeal, null, found.get(0).versionNodeId()).node();
        assertThat(pickFor(sourceDeal, "Marsh")).isEmpty();
        // Still them once renamed: the copy carries their identity.
        jdbc.update("UPDATE ownership_node SET display_name = 'Thomas Whitcombe' WHERE id = :n", Map.of("n", back.id()));
        assertThat(pickFor(sourceDeal, "Marsh")).isEmpty();
    }

    @Test
    void someoneRenamedOnTheDealIsOfferedUnderNeitherName() {
        verifyAndReopen(sourceDeal);
        jdbc.update("UPDATE ownership_node SET display_name = 'Jane Whitcombe' WHERE id = :n", Map.of("n", jane.id()));

        assertThat(pickFor(sourceDeal, "Whitcombe")).isEmpty();
        assertThat(pickFor(sourceDeal, "Jane Marsh")).isEmpty();
        assertThat(pickFor(targetDeal, "Jane Marsh")).hasSize(1);
    }

    @Test
    void anOwnerOnTheDealIsNotOfferedFromAnyOtherDealTheyAreOn() {
        Long thirdDeal = newDeal();
        assertThat(pickFor(targetDeal, "Jane Marsh")).hasSize(1);

        NodeDto copy = ownership.copyOwner(targetDeal, null, jane.id()).node();
        assertThat(pickFor(targetDeal, "Jane Marsh")).isEmpty();
        assertThat(pickFor(sourceDeal, "Jane Marsh")).isEmpty();
        assertThat(pickFor(thirdDeal, "Jane Marsh")).hasSize(2);

        ownership.deleteNode(targetDeal, copy.id(), true);
        assertThat(pickFor(targetDeal, "Jane Marsh")).singleElement()
                .satisfies(r -> assertThat(r.nodeId()).isEqualTo(jane.id()));
    }

    @Test
    void theOwnersCopiedBeneathAnEntityAreNotOfferedEither() {
        ownership.copyOwner(targetDeal, null, company.id());
        assertThat(pickFor(targetDeal, "Marsh")).isEmpty();
    }

    @Test
    void anOwnerOnTheDealIsNotOfferedFromAnotherDealsOldVersion() {
        Long thirdDeal = newDeal();
        verifyAndReopen(sourceDeal);
        ownership.deleteNode(sourceDeal, tom.id(), true);
        Long past = pickFor(targetDeal, "Tom Marsh").get(0).versionNodeId();

        ownership.copyPastOwner(targetDeal, null, past);
        assertThat(pickFor(targetDeal, "Tom Marsh")).isEmpty();
        assertThat(pickFor(thirdDeal, "Tom Marsh")).hasSize(2);
    }

    @Test
    void someoneTypedInDoesNotHideTheirNamesakes() {
        ownership.createNode(targetDeal, null, node(NodeType.INDIVIDUAL, "Jane Marsh", Map.of()));
        assertThat(pickFor(targetDeal, "Jane Marsh")).singleElement()
                .satisfies(r -> assertThat(r.nodeId()).isEqualTo(jane.id()));
    }

    @Test
    void aCopyKeepsWhoVerifiedTheOwnerWhenAndWhy() {
        jdbc.update("UPDATE ownership_node SET verification_status = 'VERIFIED_WITH_EXCEPTION',"
                        + " verification_notes = 'Passport expired, licence sighted', verified_by_user_id = :u,"
                        + " verified_at = '2026-03-04T05:06:07Z' WHERE id = :n",
                Map.of("u", officer, "n", jane.id()));
        // Copied by somebody else: the verification stays the officer's.
        signInOfficer(firm);

        // On her own, beneath the company, and out of a past version: the same verification each time.
        assertVerifiedByTheOfficer(ownership.copyOwner(targetDeal, null, jane.id()).node());
        Long second = newDeal();
        ownership.copyOwner(second, null, company.id());
        assertThat(nodesOn(second)).filteredOn(r -> "Jane Marsh".equals(r.get("display_name"))).singleElement()
                .satisfies(r -> {
                    assertThat(r.get("verified_by_user_id")).isEqualTo(officer);
                    assertThat(r.get("verification_notes")).isEqualTo("Passport expired, licence sighted");
                });
        verifyAndReopen(sourceDeal);
        ownership.deleteNode(sourceDeal, jane.id(), true);
        Long past = jdbc.queryForObject("SELECT vn.id FROM deal_version_node vn WHERE vn.source_node_id = :n",
                Map.of("n", jane.id()), Long.class);
        assertVerifiedByTheOfficer(ownership.copyPastOwner(newDeal(), null, past).node());

        // Nobody verified Tom, so his copy names nobody.
        NodeDto tomCopy = ownership.copyOwner(newDeal(), null, tom.id()).node();
        assertThat(tomCopy.verifiedAt()).isNull();
        assertThat(tomCopy.verifiedByName()).isNull();
    }

    private void assertVerifiedByTheOfficer(NodeDto copy) {
        assertThat(copy.verificationStatus()).isEqualTo(NodeVerificationStatus.VERIFIED_WITH_EXCEPTION);
        assertThat(copy.verificationNotes()).isEqualTo("Passport expired, licence sighted");
        assertThat(copy.verifiedAt()).isEqualTo(java.time.Instant.parse("2026-03-04T05:06:07Z"));
        assertThat(copy.verifiedByName()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT verified_by_user_id FROM ownership_node WHERE id = :n",
                Map.of("n", copy.id()), Long.class)).isEqualTo(officer);
    }

    @Test
    void theTrailOfAnOwnerCopiedFromAnOldVersionNamesTheDealTheyLeft() {
        jdbc.update("UPDATE ownership_node SET verified_at = now(), verified_by_user_id = :u WHERE id = :n",
                Map.of("u", officer, "n", jane.id()));
        verifyAndReopen(sourceDeal);
        ownership.deleteNode(sourceDeal, jane.id(), true);
        NodeDto copy = ownership.copyPastOwner(targetDeal, null,
                pickFor(targetDeal, "Jane Marsh").get(0).versionNodeId()).node();

        assertThat(trails.trail(targetDeal, copy.id())).filteredOn(e -> !e.currentDeal()).singleElement()
                .satisfies(e -> {
                    assertThat(e.dealId()).isEqualTo(dealRows.findById(sourceDeal).orElseThrow().getPublicId());
                    assertThat(e.versionNo()).isEqualTo(1);
                    assertThat(e.verificationStatus()).isEqualTo(NodeVerificationStatus.VERIFIED);
                    assertThat(e.verifiedAt()).isNotNull();
                    assertThat(e.verifiedByName()).isNotNull();
                });
    }

    @Test
    void pagesRunOnFromTheLiveOwnersIntoThePastOnes() {
        verifyAndReopen(sourceDeal);
        ownership.deleteNode(sourceDeal, tom.id(), true);
        var filter = new IndividualQuery.Filter(firm, null, false, "Marsh", null, null, NodeType.INDIVIDUAL);

        var first = individuals.search(filter, PageRequests.of(0, 1));
        var second = individuals.search(filter, PageRequests.of(1, 1));
        assertThat(first.totalElements()).isEqualTo(2);
        assertThat(second.totalElements()).isEqualTo(2);
        assertThat(first.items()).extracting(IndividualRowDto::displayName).containsExactly("Jane Marsh");
        assertThat(second.items()).extracting(IndividualRowDto::displayName).containsExactly("Tom Marsh");
    }

    @Test
    void aRemovedEntityIsCopiedAsTheVersionHadItWithEveryoneAndTheirEvidence() {
        Object companyIdentity = identityOf(company.id());
        verifyAndReopen(sourceDeal);
        // Takes the owners beneath, their people and the deed with it.
        ownership.deleteNode(sourceDeal, company.id(), true);
        assertThat(nodesOn(sourceDeal)).isEmpty();

        Long past = pick(NodeType.PRIVATE_COMPANY, "Marsh").get(0).versionNodeId();
        IndividualDetailDto detail = individuals.pastDetail(past);
        assertThat(detail.versionNodeId()).isEqualTo(past);
        assertThat(detail.versionNo()).isEqualTo(1);
        assertThat(detail.entity().companyNumber()).isEqualTo("1234567");
        assertThat(detail.beneath()).extracting(OwnershipSubtree.Line::displayName)
                .containsExactly("Jane Marsh", "Marsh Family Trust", "Tom Marsh");
        assertThat(detail.documentsBeneath()).isEqualTo(1);

        OwnershipService.CopiedOwner copied = ownership.copyPastOwner(targetDeal, null, past);

        assertThat(copied.ownersBeneath()).isEqualTo(3);
        assertThat(copied.sourceVersionNo()).isEqualTo(1);
        assertThat(identityOf(copied.node().id())).isEqualTo(companyIdentity);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ownership_edge e JOIN ownership_node p ON p.id = e.parent_node_id"
                + " JOIN ownership_structure s ON s.id = p.ownership_structure_id WHERE s.deal_id = :d",
                Map.of("d", targetDeal), Long.class)).isEqualTo(3);
        Map<String, Object> janeCopy = jdbc.queryForMap("SELECT n.verification_status, bo.email, bo.occupation"
                + " FROM ownership_node n JOIN ownership_structure s ON s.id = n.ownership_structure_id"
                + " JOIN beneficial_owner bo ON bo.id = n.beneficial_owner_id"
                + " WHERE s.deal_id = :d AND n.display_name = 'Jane Marsh'", Map.of("d", targetDeal));
        assertThat(janeCopy.get("email")).isEqualTo("jane@example.invalid");
        assertThat(janeCopy.get("occupation")).isEqualTo("Architect");
        assertThat(janeCopy.get("verification_status")).isEqualTo("VERIFIED");
        Map<String, Object> deedCopy = jdbc.queryForMap("SELECT doc.deal_id, doc.original_filename FROM ownership_node n"
                + " JOIN ownership_structure s ON s.id = n.ownership_structure_id"
                + " JOIN document doc ON doc.id = n.trust_deed_document_id WHERE s.deal_id = :d", Map.of("d", targetDeal));
        assertThat(deedCopy.get("deal_id")).isEqualTo(targetDeal);
        assertThat(deedCopy.get("original_filename")).isEqualTo("deed.pdf");
        // The bytes a version names outlive the live document, and are what was copied.
        verify(storage, never()).delete("deals/x/deed.pdf");
        verify(storage).copy(eq("deals/x/deed.pdf"), anyString());
    }

    @Test
    void aPastIndividualIsCopiedWithTheirPersonRecord() {
        verifyAndReopen(sourceDeal);
        ownership.deleteNode(sourceDeal, jane.id(), true);

        Long past = pick(NodeType.INDIVIDUAL, "Jane").get(0).versionNodeId();
        assertThat(individuals.pastDetail(past).person().email()).isEqualTo("jane@example.invalid");
        NodeDto copy = ownership.copyPastOwner(targetDeal, null, past).node();
        assertThat(copy.displayName()).isEqualTo("Jane Marsh");
        assertThat(copy.person().occupation()).isEqualTo("Architect");
    }

    @Test
    void aPastOwnerIsOutOfReachForAnotherFirmAndForAnAgentNotOnTheDeal() {
        verifyAndReopen(sourceDeal);
        ownership.deleteNode(sourceDeal, tom.id(), true);
        Long past = pick(NodeType.INDIVIDUAL, "Tom Marsh").get(0).versionNodeId();

        Long agent = jdbc.queryForObject("INSERT INTO app_user (email, full_name, role, real_estate_firm_id, firm_branch_id)"
                + " VALUES (:e, 'Other agent', 'AGENT', :f, :b) RETURNING id",
                Map.of("e", "owner-copy-agent-" + UUID.randomUUID() + "@test.invalid", "f", firm, "b", branch), Long.class);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new UserPrincipal(agent, "agent@test.invalid", null, Role.AGENT, firm, branch, true), null, List.of()));
        assertThat(pick(NodeType.INDIVIDUAL, "Tom Marsh")).isEmpty();
        assertThatThrownBy(() -> individuals.pastDetail(past)).isInstanceOf(ApiException.class);

        Long otherFirm = newFirm();
        newBranch(otherFirm);
        signInOfficer(otherFirm);
        Long theirDeal = newDeal(otherFirm);
        assertThat(pick(NodeType.INDIVIDUAL, "Tom Marsh")).isEmpty();
        assertThatThrownBy(() -> individuals.pastDetail(past)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> ownership.copyPastOwner(theirDeal, null, past)).isInstanceOf(ApiException.class);
        assertThat(nodesOn(theirDeal)).isEmpty();
    }

    /* ---------- helpers ---------- */

    /** What the picker is offered. */
    private List<IndividualRowDto> pick(NodeType type, String q) {
        return individuals.search(new IndividualQuery.Filter(firm, null, false, q, null, null, type),
                PageRequests.of(0, 8)).items();
    }

    /** What the picker is offered while adding an owner to {@code dealId}. */
    private List<IndividualRowDto> pickFor(Long dealId, String q) {
        var page = individuals.search(new IndividualQuery.Filter(firm, null, false, q, null, null,
                NodeType.INDIVIDUAL, false, dealId), PageRequests.of(0, 8));
        assertThat(page.totalElements()).isEqualTo(page.items().size());
        return page.items();
    }

    /** What the registers list for the same search: live owners only. */
    private List<String> registerNames(NodeType type, String q) {
        return individuals.list(new IndividualQuery.Filter(firm, null, false, q, null, null, type),
                PageRequests.of(0, 8)).items().stream().map(IndividualRowDto::displayName).toList();
    }

    /** Freezes the deal as verifying it does, then puts it back in review with its owners editable. */
    private void verifyAndReopen(Long dealId) {
        Deal deal = dealRows.findById(dealId).orElseThrow();
        deal.setStatus(DealStatus.VERIFIED);   // detached: the row itself stays in REVIEW
        versions.snapshotIfVerified(deal, (UserPrincipal) SecurityContextHolder.getContext()
                .getAuthentication().getPrincipal(), "Verified", DealStatus.REVIEW);
    }

    private List<Map<String, Object>> nodesOn(Long dealId) {
        return jdbc.queryForList("SELECT n.* FROM ownership_node n"
                + " JOIN ownership_structure s ON s.id = n.ownership_structure_id WHERE s.deal_id = :d",
                Map.of("d", dealId));
    }

    private Object identityOf(Long nodeId) {
        return jdbc.queryForObject("SELECT identity_key FROM ownership_node WHERE id = :n", Map.of("n", nodeId), Object.class);
    }

    private Long newFirm() {
        Long id = jdbc.queryForObject("INSERT INTO real_estate_firm (name, country, public_id) VALUES (:n, 'NZ', :p) RETURNING id",
                Map.of("n", "Owner copy " + UUID.randomUUID(), "p", FirmPublicIds.newId()), Long.class);
        firms.add(id);
        return id;
    }

    private Long newBranch(Long firmId) {
        return jdbc.queryForObject("INSERT INTO firm_branch (real_estate_firm_id, name, public_id) VALUES (:f, 'Ponsonby', :p) RETURNING id",
                Map.of("f", firmId, "p", FirmPublicIds.newId()), Long.class);
    }

    private final Map<Long, Long> officerOf = new HashMap<>();

    private Long signInOfficer(Long firmId) {
        String email = "owner-copy-" + UUID.randomUUID() + "@test.invalid";
        Long id = jdbc.queryForObject("INSERT INTO app_user (email, full_name, role, real_estate_firm_id)"
                + " VALUES (:e, 'Owner copy', 'AML_COMPLIANCE_OFFICER', :f) RETURNING id",
                Map.of("e", email, "f", firmId), Long.class);
        jdbc.update("INSERT INTO firm_membership (app_user_id, real_estate_firm_id, role, is_active)"
                + " VALUES (:u, :f, 'AML_COMPLIANCE_OFFICER', true)", Map.of("u", id, "f", firmId));
        officerOf.put(firmId, id);
        signIn(id, firmId);
        return id;
    }

    private void signIn(Long userId, Long firmId) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new UserPrincipal(userId, "officer@test.invalid", null, Role.AML_COMPLIANCE_OFFICER, firmId, null, true),
                null, List.of()));
    }

    private Long newDeal() {
        return newDeal(firm);
    }

    /** A deal on the firm's first branch, moved into review so its structure can be written. */
    private Long newDeal(Long firmId) {
        Long branchId = jdbc.queryForObject("SELECT id FROM firm_branch WHERE real_estate_firm_id = :f LIMIT 1",
                Map.of("f", firmId), Long.class);
        Long id = deals.create(new CreateDealRequest(
                branchId, TransactionType.SALE, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null,
                new PropertyInput("12 Queen St", null, null, null, null, null, null, null, null, null, null),
                new ClientInput("Jane Marsh", null, null, null), null, null, null)).getId();
        jdbc.update("UPDATE deal SET status = 'REVIEW' WHERE id = :d", Map.of("d", id));
        return id;
    }

    private static CreateNodeRequest node(NodeType type, String name, Map<String, Object> extra) {
        Map<String, Object> body = new HashMap<>(extra);
        body.put("nodeType", type);
        body.put("displayName", name);
        return JSON.convertValue(body, CreateNodeRequest.class);
    }
}
