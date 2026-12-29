package nz.amldock.deal;

import nz.amldock.firm.ScopeStatusGuard;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.deal.access.DealUserRepository;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The state machine and its permission checks.
 *
 * <p>One mock, and only one: {@link DealLifecycleService} is a pure function of the deal, the actor
 * and the deal's firm id apart from the per-deal grants that let an agent onto a file they did not
 * create. A stubbed-empty repository is therefore the "no grants" world every other test here
 * assumes — and {@link #dealIn} leaves the id null, so those tests never reach the lookup at all.
 */
class DealLifecycleServiceTest {

    static final Long FIRM_A = 1L;
    static final Long FIRM_B = 2L;
    static final Long BRANCH = 10L;
    static final Long OTHER_BRANCH = 11L;
    static final Long BROKER_ID = 7L;

    final DealUserRepository dealUsers = mock(DealUserRepository.class);
    final DealLifecycleService lifecycle = new DealLifecycleService(dealUsers, mock(ScopeStatusGuard.class));

    /** The agent who created the deal. */
    final UserPrincipal broker = new UserPrincipal(BROKER_ID, "broker@a.com", null, Role.AGENT, FIRM_A, BRANCH, true);
    /** A different agent in the same firm. */
    final UserPrincipal otherBroker = new UserPrincipal(8L, "other@a.com", null, Role.AGENT, FIRM_A, BRANCH, true);
    /** A compliance officer of the deal's firm. */
    final UserPrincipal amlco = new UserPrincipal(20L, "amlco@a.com", null, Role.AML_COMPLIANCE_OFFICER, FIRM_A, null, true);
    /** A second compliance officer of the same firm — a deal is tied to neither. */
    final UserPrincipal amlco2 = new UserPrincipal(21L, "amlco2@a.com", null, Role.AML_COMPLIANCE_OFFICER, FIRM_A, null, true);
    /** A compliance officer of a *different* firm. */
    final UserPrincipal foreignAmlco = new UserPrincipal(30L, "amlco@b.com", null, Role.AML_COMPLIANCE_OFFICER, FIRM_B, null, true);
    final UserPrincipal seniorManager = new UserPrincipal(40L, "sm@a.com", null, Role.SENIOR_MANAGER, FIRM_A, null, true);
    /** Level 2 of the deal's own branch. */
    final UserPrincipal salesManager = new UserPrincipal(50L, "sales@a.com", null, Role.SALES_MANAGER, FIRM_A, BRANCH, true);
    final UserPrincipal branchAdmin = new UserPrincipal(51L, "admin@a.com", null, Role.ADMIN, FIRM_A, BRANCH, true);
    /** Level 2 of another branch of the same firm. */
    final UserPrincipal otherBranchManager =
            new UserPrincipal(52L, "sales2@a.com", null, Role.SALES_MANAGER, FIRM_A, OTHER_BRANCH, true);

    static Deal dealIn(DealStatus status) {
        Deal d = new Deal();
        d.setStatus(status);
        d.setCreatedByUserId(BROKER_ID);
        d.setFirmBranchId(BRANCH);
        return d;
    }

    /** The same deal with a persisted id, which is what a grant is looked up against. */
    static Deal savedDealIn(DealStatus status, Long id) {
        Deal d = dealIn(status);
        ReflectionTestUtils.setField(d, "id", id);
        return d;
    }

    /* ---------- the happy path, end to end ---------- */

    @Test
    void aDealWalksTheWholeLifecycle() {
        Deal d = dealIn(DealStatus.NEW);

        // Submitting marks the deal ready: there is no staging status in between.
        assertThat(lifecycle.transition(d, broker, DealAction.SUBMIT, FIRM_A, null)).isEqualTo(DealStatus.NEW);
        assertThat(d.getStatus()).isEqualTo(DealStatus.REVIEW);

        // Any compliance officer of the firm may act - a deal is assigned to none of them.
        lifecycle.transition(d, amlco2, DealAction.VERIFY, FIRM_A, "Documents all sighted");
        assertThat(d.getStatus()).isEqualTo(DealStatus.VERIFIED);
        assertThat(d.getDecidedByUserId()).isEqualTo(amlco2.id());
        assertThat(d.getDecidedAt()).isNotNull();

        lifecycle.transition(d, amlco, DealAction.CLOSE, FIRM_A, null);
        assertThat(d.getStatus()).isEqualTo(DealStatus.CLOSED);
        // The sign-off survives closing — closing does not un-verify anything.
        assertThat(d.getDecidedByUserId()).isEqualTo(amlco2.id());
    }

    /** NEW and REVIEW are the same state as far as anyone's rights go: a NEW deal verifies directly. */
    @Test
    void aNewDealMayBeVerifiedWithoutBeingSubmitted() {
        Deal d = dealIn(DealStatus.NEW);

        assertThat(lifecycle.transition(d, amlco, DealAction.VERIFY, FIRM_A, null)).isEqualTo(DealStatus.NEW);

        assertThat(d.getStatus()).isEqualTo(DealStatus.VERIFIED);
        assertThat(d.getDecidedByUserId()).isEqualTo(amlco.id());
    }

    @Test
    void aNewDealMayBePutOnHold() {
        Deal d = dealIn(DealStatus.NEW);

        lifecycle.transition(d, salesManager, DealAction.HOLD, FIRM_A, "Waiting on the trust deed");

        assertThat(d.getStatus()).isEqualTo(DealStatus.ON_HOLD);
    }

    @Test
    void holdingAndRevertingSendsTheDealBackToNew() {
        Deal d = dealIn(DealStatus.REVIEW);

        lifecycle.transition(d, amlco, DealAction.HOLD, FIRM_A, "Waiting on the trust deed");
        assertThat(d.getStatus()).isEqualTo(DealStatus.ON_HOLD);

        lifecycle.transition(d, amlco, DealAction.REVERT, FIRM_A, "Please attach the amended deed");
        assertThat(d.getStatus()).isEqualTo(DealStatus.NEW);
    }

    /** A decider can resume an on-hold deal straight into review; the agent cannot. */
    @Test
    void aReviewerCanResumeAnOnHoldDealIntoReview() {
        Deal d = dealIn(DealStatus.ON_HOLD);

        assertThatThrownBy(() -> lifecycle.transition(d, broker, DealAction.RESUME, FIRM_A, "deed arrived"))
                .isInstanceOf(ForbiddenException.class);
        assertThat(d.getStatus()).isEqualTo(DealStatus.ON_HOLD);

        lifecycle.transition(d, amlco, DealAction.RESUME, FIRM_A, "Trust deed received");
        assertThat(d.getStatus()).isEqualTo(DealStatus.REVIEW);
    }

    /** RESUME (or revert) is the way off hold; submit and verify still are not. */
    @Test
    void anOnHoldDealIsNotSubmittedOrVerifiedDirectly() {
        Deal d = dealIn(DealStatus.ON_HOLD);

        assertThatThrownBy(() -> lifecycle.transition(d, broker, DealAction.SUBMIT, FIRM_A, null))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("ON_HOLD");
        assertThatThrownBy(() -> lifecycle.transition(d, amlco, DealAction.VERIFY, FIRM_A, "looks fine"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("ON_HOLD");
    }

    /* ---------- every action rejects every status it does not start from ---------- */

    @ParameterizedTest
    @EnumSource(DealAction.class)
    void eachActionIsRejectedFromEveryOtherStatus(DealAction action) {
        Set<DealStatus> allowed = allowedFrom(action);

        for (DealStatus from : EnumSet.allOf(DealStatus.class)) {
            if (allowed.contains(from)) continue;
            Deal d = dealIn(from);
            assertThatThrownBy(() -> lifecycle.transition(d, seniorManager, action, FIRM_A, "a note"))
                    .as("%s from %s", action, from)
                    .isInstanceOf(BadRequestException.class);
            assertThat(d.getStatus()).as("status untouched after a rejected %s", action).isEqualTo(from);
        }
    }

    /** Mirrors DealLifecycleService.RULES. Kept here so a table change fails this test loudly. */
    private static Set<DealStatus> allowedFrom(DealAction action) {
        return switch (action) {
            case SUBMIT        -> EnumSet.of(DealStatus.NEW);
            case HOLD, VERIFY  -> EnumSet.of(DealStatus.NEW, DealStatus.REVIEW);
            case RESUME        -> EnumSet.of(DealStatus.ON_HOLD);
            case CLOSE, REOPEN -> EnumSet.of(DealStatus.VERIFIED);
            case UNCLOSE       -> EnumSet.of(DealStatus.CLOSED);
            case REVERT        -> EnumSet.of(DealStatus.REVIEW, DealStatus.ON_HOLD, DealStatus.VERIFIED);
        };
    }

    /* ---------- coming back from closed ---------- */

    @Test
    void aClosedDealGoesBackToVerified() {
        Deal d = dealIn(DealStatus.CLOSED);

        DealStatus previous = lifecycle.transition(d, amlco, DealAction.UNCLOSE, FIRM_A, "Wrong sale price");

        assertThat(previous).isEqualTo(DealStatus.CLOSED);
        assertThat(d.getStatus()).isEqualTo(DealStatus.VERIFIED);
    }

    @Test
    void unclosingDemandsAReason() {
        assertThatThrownBy(() -> lifecycle.transition(
                dealIn(DealStatus.CLOSED), amlco, DealAction.UNCLOSE, FIRM_A, null))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("note is required");
    }

    @Test
    void unclosingKeepsTheOriginalSignOff() {
        Deal d = dealIn(DealStatus.CLOSED);
        // Verified by one officer, a week ago; reopened by a different one today.
        Instant signedOffAt = Instant.parse("2026-09-20T02:00:00Z");
        d.setDecidedByUserId(amlco.id());
        d.setDecidedAt(signedOffAt);

        lifecycle.transition(d, amlco2, DealAction.UNCLOSE, FIRM_A, "Wrong sale price");

        // Landing on VERIFIED is not a verification. Re-stamping here would credit the person who
        // undid the closure with a sign-off they never made, and lose the one who did.
        assertThat(d.getDecidedByUserId()).isEqualTo(amlco.id());
        assertThat(d.getDecidedAt()).isEqualTo(signedOffAt);
    }

    @Test
    void verifyingNormallyStillStampsTheDecider() {
        Deal d = dealIn(DealStatus.REVIEW);

        lifecycle.transition(d, amlco, DealAction.VERIFY, FIRM_A, "Checked the structure");

        assertThat(d.getDecidedByUserId()).isEqualTo(amlco.id());
        assertThat(d.getDecidedAt()).isNotNull();
    }

    @Test
    void anAgentMayNotUncloseADeal() {
        assertThatThrownBy(() -> lifecycle.transition(
                dealIn(DealStatus.CLOSED), broker, DealAction.UNCLOSE, FIRM_A, "let me back in"))
                .isInstanceOf(ForbiddenException.class);
    }

    /* ---------- notes ---------- */

    @Test
    void verifyingNeedsNoNote() {
        Deal d = dealIn(DealStatus.REVIEW);

        lifecycle.transition(d, amlco, DealAction.VERIFY, FIRM_A, null);
        assertThat(d.getStatus()).isEqualTo(DealStatus.VERIFIED);

        Deal blank = dealIn(DealStatus.REVIEW);
        lifecycle.transition(blank, amlco, DealAction.VERIFY, FIRM_A, "   ");
        assertThat(blank.getStatus()).isEqualTo(DealStatus.VERIFIED);
    }

    @Test
    void theVerbsThatChangeAComplianceOutcomeDemandANoteAndAnOptionalOneMustBeReal() {
        assertThatThrownBy(() -> lifecycle.transition(dealIn(DealStatus.REVIEW), amlco, DealAction.HOLD, FIRM_A, null))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("note is required");
        assertThatThrownBy(() -> lifecycle.transition(dealIn(DealStatus.REVIEW), amlco, DealAction.VERIFY, FIRM_A, "hm"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("min 3");
        assertThatThrownBy(() -> lifecycle.transition(dealIn(DealStatus.REVIEW), amlco, DealAction.REVERT, FIRM_A, "  "))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> lifecycle.transition(dealIn(DealStatus.VERIFIED), amlco, DealAction.REVERT, FIRM_A, null))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("note is required");
    }

    @Test
    void theRoutineVerbsDoNot() {
        assertThatCode(() -> lifecycle.transition(dealIn(DealStatus.NEW), broker, DealAction.SUBMIT, FIRM_A, null))
                .doesNotThrowAnyException();
        assertThatCode(() -> lifecycle.transition(dealIn(DealStatus.VERIFIED), amlco, DealAction.CLOSE, FIRM_A, null))
                .doesNotThrowAnyException();
    }

    /* ---------- who may revert, and from where ---------- */

    /** Sending a deal back is the deciders' move; the agent keeps working it, they don't move it. */
    @Test
    void aBrokerMayNotRevertAtAll() {
        for (DealStatus s : EnumSet.of(DealStatus.REVIEW, DealStatus.ON_HOLD, DealStatus.VERIFIED)) {
            assertThatThrownBy(() -> lifecycle.transition(
                    dealIn(s), broker, DealAction.REVERT, FIRM_A, "changed my mind"))
                    .as("broker reverting a %s deal", s)
                    .isInstanceOf(ForbiddenException.class);
        }
    }

    @Test
    void aBrokerMayNotSubmitSomebodyElsesDeal() {
        assertThatThrownBy(() -> lifecycle.transition(
                dealIn(DealStatus.NEW), otherBroker, DealAction.SUBMIT, FIRM_A, null))
                .isInstanceOf(ForbiddenException.class)
                .hasMessageContaining("Not your deal");
    }

    /* ---------- cross-firm and cross-branch ---------- */

    @Test
    void aComplianceOfficerOfAnotherFirmCannotTouchTheDeal() {
        for (DealAction action : DealAction.values()) {
            Deal d = dealIn(DealStatus.REVIEW);
            assertThatThrownBy(() -> lifecycle.transition(d, foreignAmlco, action, FIRM_A, "a note"))
                    .as("%s by a foreign compliance officer", action)
                    .isInstanceOf(ForbiddenException.class)
                    .hasMessageContaining("Not your firm's deal");
        }
    }

    /** Level 2 decides for its own branch and no other, even within the same firm. */
    @Test
    void aBranchManagerOfAnotherBranchCannotTouchTheDeal() {
        for (DealAction action : DealAction.values()) {
            Deal d = dealIn(DealStatus.REVIEW);
            assertThatThrownBy(() -> lifecycle.transition(d, otherBranchManager, action, FIRM_A, "a note"))
                    .as("%s by another branch's sales manager", action)
                    .isInstanceOf(ForbiddenException.class)
                    .hasMessageContaining("Not your branch's deal");
        }
        assertThatThrownBy(() -> lifecycle.assertEditable(dealIn(DealStatus.NEW), otherBranchManager, FIRM_A))
                .isInstanceOf(ForbiddenException.class);
    }

    /** A branch id is never the only thing between two reporting entities. */
    @Test
    void aBranchManagerOfAnotherFirmIsRefusedEvenWithAMatchingBranchId() {
        UserPrincipal foreign = new UserPrincipal(53L, "sales@b.com", null, Role.SALES_MANAGER, FIRM_B, BRANCH, true);

        assertThatThrownBy(() -> lifecycle.transition(dealIn(DealStatus.REVIEW), foreign, DealAction.VERIFY, FIRM_A, null))
                .isInstanceOf(ForbiddenException.class)
                .hasMessageContaining("Not your firm's deal");
    }

    @Test
    void aDealWithNoResolvableFirmIsClosedToReviewers() {
        assertThatThrownBy(() -> lifecycle.transition(
                dealIn(DealStatus.REVIEW), amlco, DealAction.VERIFY, null, "all good"))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> lifecycle.transition(
                dealIn(DealStatus.REVIEW), salesManager, DealAction.VERIFY, null, "all good"))
                .isInstanceOf(ForbiddenException.class);
    }

    /* ---------- who may act at all ---------- */

    /** Level 2 — branch admin and sales manager alike — drives the lifecycle of its own branch. */
    @Test
    void aBranchManagerDrivesTheLifecycleOfTheirOwnBranch() {
        for (UserPrincipal manager : List.of(salesManager, branchAdmin)) {
            Deal d = dealIn(DealStatus.NEW);
            lifecycle.transition(d, manager, DealAction.SUBMIT, FIRM_A, null);
            lifecycle.transition(d, manager, DealAction.HOLD, FIRM_A, "waiting on the deed");
            lifecycle.transition(d, manager, DealAction.RESUME, FIRM_A, "deed arrived");
            lifecycle.transition(d, manager, DealAction.VERIFY, FIRM_A, null);
            assertThat(d.getStatus()).as("%s verified", manager.role()).isEqualTo(DealStatus.VERIFIED);
            assertThat(d.getDecidedByUserId()).isEqualTo(manager.id());

            lifecycle.transition(d, manager, DealAction.REVERT, FIRM_A, "wrong client on the file");
            assertThat(d.getStatus()).isEqualTo(DealStatus.NEW);
            assertThat(d.getDecidedByUserId()).isNull();
        }
    }

    @Test
    void onlyADeciderMayVerify() {
        for (DealStatus s : EnumSet.of(DealStatus.NEW, DealStatus.REVIEW)) {
            assertThatThrownBy(() -> lifecycle.transition(
                    dealIn(s), broker, DealAction.VERIFY, FIRM_A, "looks fine to me"))
                    .as("broker verifying a %s deal", s)
                    .isInstanceOf(ForbiddenException.class);
        }
    }

    @Test
    void whoIsWho() {
        for (Role r : Role.values()) {
            boolean decider = r.isFirmLevel() || r == Role.ADMIN || r == Role.SALES_MANAGER;
            boolean author = r == Role.AGENT || r == Role.AGENT_PA;
            assertThat(DealLifecycleService.isDecider(r)).as("%s decides", r).isEqualTo(decider);
            assertThat(DealLifecycleService.isDealAuthor(r)).as("%s authors", r).isEqualTo(author);
            assertThat(DealLifecycleService.canCreateDeal(r)).as("%s creates", r).isEqualTo(decider || author);
        }
    }

    /* ---------- editability ---------- */

    @Test
    void anOpenDealIsEditableByItsBrokerAndByEveryDeciderOfItsScope() {
        for (DealStatus s : DealLifecycleService.OPEN_STATUSES) {
            for (UserPrincipal actor : List.of(broker, amlco, seniorManager, salesManager, branchAdmin)) {
                assertThatCode(() -> lifecycle.assertEditable(dealIn(s), actor, FIRM_A))
                        .as("%s editing a %s deal", actor.role(), s)
                        .doesNotThrowAnyException();
            }
        }
    }

    /**
     * The two states carrying a sign-off. Editing the evidence under one would make the sign-off
     * untrue, so it takes a reopen or a revert — which puts the decision on the record.
     */
    @Test
    void nobodyEditsASignedOffDeal() {
        for (DealStatus s : EnumSet.of(DealStatus.VERIFIED, DealStatus.CLOSED)) {
            for (UserPrincipal actor : List.of(amlco, seniorManager, salesManager, branchAdmin, broker)) {
                assertThatThrownBy(() -> lifecycle.assertEditable(dealIn(s), actor, FIRM_A))
                        .as("%s editing a %s deal", actor.role(), s)
                        .isInstanceOf(BadRequestException.class)
                        .hasMessageContaining("cannot be edited");
            }
        }
    }

    @Test
    void aForeignReviewerIsStillRefusedOnASubmittedDeal() {
        // The window is per status, not per firm. Scope is checked first and separately, so
        // relaxing one must not quietly relax the other.
        assertThatThrownBy(() -> lifecycle.assertEditable(dealIn(DealStatus.REVIEW), foreignAmlco, FIRM_A))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void anotherBrokersDealIsNotEditable() {
        for (DealStatus s : DealLifecycleService.OPEN_STATUSES) {
            assertThatThrownBy(() -> lifecycle.assertEditable(dealIn(s), otherBroker, FIRM_A))
                    .as("another broker editing a %s deal", s)
                    .isInstanceOf(ForbiddenException.class);
        }
    }

    /** Agents, auditors and finance never decide, and the read-only roles never write. */
    @Test
    void theOpenWindowIsTheSameForEveryRoleThatWrites() {
        for (DealStatus s : DealStatus.values()) {
            boolean open = EnumSet.of(DealStatus.NEW, DealStatus.REVIEW, DealStatus.ON_HOLD).contains(s);
            for (Role r : EnumSet.of(Role.AGENT, Role.AGENT_PA, Role.ADMIN, Role.SALES_MANAGER,
                    Role.AML_COMPLIANCE_OFFICER, Role.AML_SUPPORT_OFFICER, Role.SENIOR_MANAGER)) {
                assertThat(DealLifecycleService.canEditContent(s, r)).as("%s edits in %s", r, s).isEqualTo(open);
                assertThat(DealLifecycleService.canUploadDocuments(s, r)).as("%s uploads in %s", r, s).isEqualTo(open);
            }
            for (Role r : EnumSet.of(Role.ROOT, Role.AUDIT, Role.FINANCE)) {
                assertThat(DealLifecycleService.canEditContent(s, r)).as("%s edits in %s", r, s).isFalse();
                assertThat(DealLifecycleService.canUploadDocuments(s, r)).as("%s uploads in %s", r, s).isFalse();
            }
        }
    }

    /* ---------- the decision stamp ---------- */

    @Test
    void revertingAVerifiedDealReturnsItToNewAndClearsItsSignOff() {
        Deal d = dealIn(DealStatus.REVIEW);
        lifecycle.transition(d, amlco, DealAction.VERIFY, FIRM_A, "verified");
        assertThat(d.getDecidedByUserId()).isNotNull();

        // Leaving VERIFIED must not leave a sign-off standing for a deal that is no longer
        // verified. REVERT is one way out; REOPEN below is the other, and both clear it. The
        // version the sign-off points at is stamped as reopened by DealService.act.
        assertThat(lifecycle.transition(d, salesManager, DealAction.REVERT, FIRM_A, "Wrong client recorded"))
                .isEqualTo(DealStatus.VERIFIED);

        assertThat(d.getStatus()).isEqualTo(DealStatus.NEW);
        assertThat(d.getDecidedByUserId()).isNull();
        assertThat(d.getDecidedAt()).isNull();
    }

    /* ---------- reopen ---------- */

    /** It lands in REVIEW, the counterpart to revert's NEW. */
    @Test
    void reopeningAVerifiedDealReturnsItToReview() {
        Deal d = dealIn(DealStatus.REVIEW);
        lifecycle.transition(d, amlco, DealAction.VERIFY, FIRM_A, "checked the title");

        assertThat(lifecycle.transition(d, amlco2, DealAction.REOPEN, FIRM_A, "new ID supplied"))
                .isEqualTo(DealStatus.VERIFIED);
        assertThat(d.getStatus()).isEqualTo(DealStatus.REVIEW);
    }

    /**
     * The sign-off does not survive on the deal. It survives on the version, which is the whole
     * reason reopening is allowed at all — see DealVersion.
     */
    @Test
    void reopeningClearsTheSignOffFromTheDeal() {
        Deal d = dealIn(DealStatus.REVIEW);
        lifecycle.transition(d, amlco, DealAction.VERIFY, FIRM_A, "checked the title");
        assertThat(d.getDecidedByUserId()).isNotNull();

        lifecycle.transition(d, amlco, DealAction.REOPEN, FIRM_A, "new ID supplied");

        assertThat(d.getDecidedByUserId()).isNull();
        assertThat(d.getDecidedAt()).isNull();
    }

    /** Taking a sign-off back is the same decision as giving one, so it is the same people. */
    @Test
    void onlyADeciderOfTheDealsScopeMayReopen() {
        assertThatThrownBy(() -> lifecycle.transition(
                dealIn(DealStatus.VERIFIED), broker, DealAction.REOPEN, FIRM_A, "let me back in"))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> lifecycle.transition(
                dealIn(DealStatus.VERIFIED), otherBranchManager, DealAction.REOPEN, FIRM_A, "let me back in"))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> lifecycle.transition(
                dealIn(DealStatus.VERIFIED), foreignAmlco, DealAction.REOPEN, FIRM_A, "let me back in"))
                .isInstanceOf(ForbiddenException.class);

        assertThatCode(() -> lifecycle.transition(
                dealIn(DealStatus.VERIFIED), amlco, DealAction.REOPEN, FIRM_A, "new ID supplied"))
                .doesNotThrowAnyException();
        assertThatCode(() -> lifecycle.transition(
                dealIn(DealStatus.VERIFIED), salesManager, DealAction.REOPEN, FIRM_A, "new ID supplied"))
                .doesNotThrowAnyException();
    }

    /** Undoing a sign-off has to say why, exactly as making one does. */
    @Test
    void reopeningDemandsANote() {
        assertThatThrownBy(() -> lifecycle.transition(
                dealIn(DealStatus.VERIFIED), amlco, DealAction.REOPEN, FIRM_A, null))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("note is required");
        assertThatThrownBy(() -> lifecycle.transition(
                dealIn(DealStatus.VERIFIED), amlco, DealAction.REOPEN, FIRM_A, "no"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("min 3");
    }

    /** A closed deal goes back by unclosing to VERIFIED first; reopening is not a way around that. */
    @Test
    void aClosedDealCannotBeReopened() {
        assertThatThrownBy(() -> lifecycle.transition(
                dealIn(DealStatus.CLOSED), seniorManager, DealAction.REOPEN, FIRM_A, "reopening"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("cannot be reopened");
    }

    /** A reopened deal is open again, for its agent as much as for the deciders. */
    @Test
    void aReopenedDealIsEditableAgain() {
        Deal d = dealIn(DealStatus.REVIEW);
        lifecycle.transition(d, amlco, DealAction.VERIFY, FIRM_A, "checked the title");
        lifecycle.transition(d, amlco, DealAction.REOPEN, FIRM_A, "new ID supplied");

        assertThatCode(() -> lifecycle.assertEditable(d, amlco, FIRM_A)).doesNotThrowAnyException();
        assertThatCode(() -> lifecycle.assertEditable(d, broker, FIRM_A)).doesNotThrowAnyException();
    }

    /* ---------- read scope ---------- */

    @Test
    void anAgentStillSeesOnlyTheirOwnDeals() {
        Deal d = dealIn(DealStatus.REVIEW);

        assertThatCode(() -> lifecycle.assertCanRead(d, broker, FIRM_A)).doesNotThrowAnyException();
        assertThatThrownBy(() -> lifecycle.assertCanRead(d, otherBroker, FIRM_A))
                .isInstanceOf(ForbiddenException.class).hasMessageContaining("Not your deal");
    }

    @Test
    void complianceSeesTheirOwnFirmAndNoOther() {
        Deal d = dealIn(DealStatus.REVIEW);

        assertThatCode(() -> lifecycle.assertCanRead(d, amlco, FIRM_A)).doesNotThrowAnyException();
        assertThatThrownBy(() -> lifecycle.assertCanRead(d, foreignAmlco, FIRM_A))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void aBranchManagerSeesTheirOwnBranchAndNoOther() {
        Deal d = dealIn(DealStatus.REVIEW);

        assertThatCode(() -> lifecycle.assertCanRead(d, branchAdmin, FIRM_A)).doesNotThrowAnyException();
        assertThatThrownBy(() -> lifecycle.assertCanRead(d, otherBranchManager, FIRM_A))
                .isInstanceOf(ForbiddenException.class).hasMessageContaining("Not your branch's deal");
    }

    @Test
    void anAgentAddedToADealMayReadItAndWorkIt() {
        Deal d = savedDealIn(DealStatus.REVIEW, 99L);
        when(dealUsers.existsByDealIdAndUserId(99L, otherBroker.id())).thenReturn(true);

        assertThatCode(() -> lifecycle.assertCanRead(d, otherBroker, FIRM_A)).doesNotThrowAnyException();
        // Opening a deal you cannot touch is not working it — the grant carries both.
        assertThatCode(() -> lifecycle.assertEditable(d, otherBroker, FIRM_A)).doesNotThrowAnyException();
    }

    @Test
    void aGrantOnOneDealDoesNotReachAnother() {
        when(dealUsers.existsByDealIdAndUserId(99L, otherBroker.id())).thenReturn(true);

        assertThatThrownBy(() -> lifecycle.assertCanRead(savedDealIn(DealStatus.NEW, 100L), otherBroker, FIRM_A))
                .isInstanceOf(ForbiddenException.class).hasMessageContaining("Not your deal");
    }

    /**
     * NV-07. Authorship and grants are never revoked when a user is moved, so the deal's firm is
     * checked as well: an agent moved to firm B loses firm A's deals, their own included.
     */
    @Test
    void anAgentMovedToAnotherFirmLosesTheirOldDeals() {
        Deal d = dealIn(DealStatus.NEW);
        UserPrincipal movedBroker = new UserPrincipal(BROKER_ID, "broker@b.com", null, Role.AGENT, FIRM_B, 30L, true);

        assertThatThrownBy(() -> lifecycle.assertCanRead(d, movedBroker, FIRM_A))
                .isInstanceOf(ForbiddenException.class).hasMessageContaining("Not your firm's deal");
        assertThatThrownBy(() -> lifecycle.assertEditable(d, movedBroker, FIRM_A))
                .isInstanceOf(ForbiddenException.class).hasMessageContaining("Not your firm's deal");
    }

    @Test
    void aGrantDoesNotFollowAnAgentToAnotherFirm() {
        Deal d = savedDealIn(DealStatus.NEW, 99L);
        UserPrincipal movedPa = new UserPrincipal(8L, "pa@b.com", null, Role.AGENT_PA, FIRM_B, 30L, true);
        when(dealUsers.existsByDealIdAndUserId(99L, movedPa.id())).thenReturn(true);

        assertThatThrownBy(() -> lifecycle.assertCanRead(d, movedPa, FIRM_A))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> lifecycle.assertEditable(d, movedPa, FIRM_A))
                .isInstanceOf(ForbiddenException.class);
    }

    /**
     * Audit finding 31. A move between branches of the same firm leaves the old branch's deals
     * behind too, the agent's own and the ones they were added to.
     */
    @Test
    void anAgentMovedToAnotherBranchLosesItsDeals() {
        Deal own = dealIn(DealStatus.NEW);
        Deal shared = savedDealIn(DealStatus.NEW, 99L);
        when(dealUsers.existsByDealIdAndUserId(99L, otherBroker.id())).thenReturn(true);

        for (Role role : List.of(Role.AGENT, Role.AGENT_PA)) {
            UserPrincipal movedAuthor = new UserPrincipal(BROKER_ID, "broker@a.com", null, role, FIRM_A, OTHER_BRANCH, true);
            UserPrincipal movedGuest = new UserPrincipal(otherBroker.id(), "other@a.com", null, role, FIRM_A, OTHER_BRANCH, true);

            assertThatThrownBy(() -> lifecycle.assertCanRead(own, movedAuthor, FIRM_A))
                    .isInstanceOf(ForbiddenException.class).hasMessageContaining("Not your branch's deal");
            assertThatThrownBy(() -> lifecycle.assertEditable(own, movedAuthor, FIRM_A))
                    .isInstanceOf(ForbiddenException.class).hasMessageContaining("Not your branch's deal");
            assertThatThrownBy(() -> lifecycle.assertCanRead(shared, movedGuest, FIRM_A))
                    .isInstanceOf(ForbiddenException.class).hasMessageContaining("Not your branch's deal");
            assertThatThrownBy(() -> lifecycle.assertEditable(shared, movedGuest, FIRM_A))
                    .isInstanceOf(ForbiddenException.class).hasMessageContaining("Not your branch's deal");
        }

        // Back in the branch, both work again: nothing was taken away, only held to the seat.
        assertThatCode(() -> lifecycle.assertEditable(own, broker, FIRM_A)).doesNotThrowAnyException();
        assertThatCode(() -> lifecycle.assertEditable(shared, otherBroker, FIRM_A)).doesNotThrowAnyException();
    }

    @Test
    void financeSeesNoDeals() {
        UserPrincipal finance = new UserPrincipal(60L, "fin@a.com", null, Role.FINANCE, FIRM_A, BRANCH, true);

        assertThatThrownBy(() -> lifecycle.assertCanRead(dealIn(DealStatus.NEW), finance, FIRM_A))
                .isInstanceOf(ForbiddenException.class);
    }
}
