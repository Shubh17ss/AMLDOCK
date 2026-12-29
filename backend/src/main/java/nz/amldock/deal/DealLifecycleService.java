package nz.amldock.deal;

import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.deal.access.DealUserRepository;
import nz.amldock.firm.ScopeStatusGuard;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The deal's state machine and the permission checks guarding it.
 *
 * <p>Every status change goes through {@link #transition}, so {@link #RULES} is the only place a
 * status changes. That is the whole design: a new state or a new verb is a row, not another
 * method carrying its own half-remembered checks. (There used to be one exception, a senior
 * manager's override that could force any status; it was removed with the role redesign.)
 *
 * <p><b>Scope.</b> Every entry point takes the deal's firm id and checks it, and a branch manager
 * is held to the deal's branch as well. The version this replaced checked the actor's
 * <em>role</em> and nothing else on the decision paths, which let a compliance officer of one
 * reporting entity act on another's deals by id.
 */
@Service
public class DealLifecycleService {

    /**
     * The grants that let an agent onto a deal they did not create.
     *
     * <p>The one dependency this class has, and it earns it: "may this actor read this deal" is
     * exactly the question here, and the answer now has a row behind it. Every other rule is still
     * a pure function of the deal, the actor and the firm.
     */
    private final DealUserRepository dealUsers;

    /** A deactivated branch's deals are read-only to everyone; see {@link #assertBranchWritable}. */
    private final ScopeStatusGuard scope;

    public DealLifecycleService(DealUserRepository dealUsers, ScopeStatusGuard scope) {
        this.dealUsers = dealUsers;
        this.scope = scope;
    }

    /** Who a rule admits. Both are additionally scoped to the deal's own firm (and branch). */
    private enum Who {
        /** The agent who created it or was added to it, or any decider of the deal's scope. */
        EDITOR,
        /** A decider: level 1 of the deal's firm, or level 2 of the deal's branch. */
        REVIEWER
    }

    private record Rule(Set<DealStatus> from, DealStatus to, Who who, boolean noteRequired) {}

    /**
     * The transition table.
     *
     * <pre>
     *   submit   NEW                        → REVIEW     (the agent's "this is ready")
     *   hold     NEW, REVIEW                → ON_HOLD
     *   resume   ON_HOLD                    → REVIEW
     *   verify   NEW, REVIEW                → VERIFIED
     *   revert   REVIEW, ON_HOLD, VERIFIED  → NEW
     *   reopen   VERIFIED                   → REVIEW
     *   close    VERIFIED                   → CLOSED
     *   unclose  CLOSED                     → VERIFIED
     * </pre>
     *
     * <p>NEW and REVIEW are the same state as far as anyone's rights go: both are open for
     * editing, both can be put on hold, and both can be verified directly. REVIEW survives as a
     * marker — the agent has said "this is ready" — not as a lock. Submitting is still how an
     * agent says it.
     *
     * <p>ON_HOLD is the only negative outcome. It has two exits: back to NEW, or RESUME straight to
     * REVIEW when the deciders were only waiting on something and can carry on themselves.
     * Resuming takes a note, so the record says why.
     *
     * <p>Two edges leave VERIFIED backwards: REOPEN to REVIEW, and REVERT to NEW. Both are safe
     * because verifying writes a {@link nz.amldock.deal.version.DealVersion} first — the sign-off
     * points at a copy, so the live deal is free to move — and both stamp that version with who
     * took it back and why (DealService.act).
     *
     * <p>UNCLOSE is the way back from CLOSED, and it lands on VERIFIED rather than REVIEW because
     * nothing about the verification is in question — what a reviewer comes back for is the sale
     * detail recorded on the way out, and correcting that means closing again. It is the one edge
     * that reaches VERIFIED without being a sign-off, which is why {@code stampDecision} and
     * {@code DealVersionService.snapshotIfVerified} both have to know where it came from. That is
     * safe only because nothing reaches CLOSED except from VERIFIED.
     */
    private static final Map<DealAction, Rule> RULES = Map.of(
        DealAction.SUBMIT, new Rule(EnumSet.of(DealStatus.NEW),      DealStatus.REVIEW,   Who.EDITOR,   false),
        DealAction.HOLD,   new Rule(EnumSet.of(DealStatus.NEW,
                                               DealStatus.REVIEW),   DealStatus.ON_HOLD,  Who.REVIEWER, true),
        DealAction.RESUME, new Rule(EnumSet.of(DealStatus.ON_HOLD),  DealStatus.REVIEW,   Who.REVIEWER, true),
        // Optional since the readiness check: the system now checks what a verify note used to
        // be asked to vouch for, so the reviewer adds one only when there is something to say.
        DealAction.VERIFY, new Rule(EnumSet.of(DealStatus.NEW,
                                               DealStatus.REVIEW),   DealStatus.VERIFIED, Who.REVIEWER, false),
        DealAction.CLOSE,  new Rule(EnumSet.of(DealStatus.VERIFIED), DealStatus.CLOSED,   Who.REVIEWER, false),
        DealAction.REOPEN, new Rule(EnumSet.of(DealStatus.VERIFIED), DealStatus.REVIEW,   Who.REVIEWER, true),
        DealAction.UNCLOSE, new Rule(EnumSet.of(DealStatus.CLOSED), DealStatus.VERIFIED, Who.REVIEWER, true),
        DealAction.REVERT, new Rule(EnumSet.of(DealStatus.REVIEW,
                                               DealStatus.ON_HOLD,
                                               DealStatus.VERIFIED), DealStatus.NEW,      Who.REVIEWER, true));

    /**
     * The statuses a deal's content may be changed in, by anyone who may change it at all: every
     * status before a sign-off.
     *
     * <p>One window for everyone. It used to be two — NEW alone for the agent, NEW through ON_HOLD
     * for compliance — on the theory that submitting handed the deal over. The role redesign
     * dropped that: an agent works their deal until it is verified, and a compliance officer or
     * branch manager no longer has to bounce it back to fix a detail.
     *
     * <p>VERIFIED and CLOSED are deliberately absent. Those carry a sign-off, and quietly editing
     * the evidence underneath one would make the sign-off untrue. Reopening or reverting first puts
     * that decision on the record, which is the point.
     */
    public static final Set<DealStatus> OPEN_STATUSES = EnumSet.of(
            DealStatus.NEW, DealStatus.REVIEW, DealStatus.ON_HOLD);

    /** Whether a deal in this status is still open to changes — anyone's. */
    public static boolean isOpen(DealStatus status) {
        return status != null && OPEN_STATUSES.contains(status);
    }

    /**
     * Whether this role may change the content of a deal in this status. Who the deal is theirs to
     * change is {@link #assertEditable}'s question; this is the status half, and it is the same for
     * every role that writes deals.
     */
    public static boolean canEditContent(DealStatus status, Role role) {
        return writesDeals(role) && isOpen(status);
    }

    /* ---------- entry points ---------- */

    /**
     * Runs a lifecycle verb and returns the status the deal came from.
     *
     * <p>Permission is checked before state, so someone who may not act at all is told that,
     * rather than being told which states the deal is not in.
     */
    public DealStatus transition(Deal deal, UserPrincipal actor, DealAction action,
                                 Long dealFirmId, String note) {
        Rule rule = RULES.get(action);
        if (rule == null) {
            throw new BadRequestException("Unknown action " + action);
        }

        assertActor(deal, actor, dealFirmId, rule.who());

        DealStatus previous = deal.getStatus();
        if (!rule.from().contains(previous)) {
            throw new BadRequestException("A deal in " + previous + " cannot be " + past(action)
                    + " (allowed from: " + rule.from() + ")");
        }
        if (rule.noteRequired()) {
            requireNote(note, "A note is required to " + action.name().toLowerCase().replace('_', ' '));
        } else if (note != null && !note.isBlank()) {
            // Optional, but a note that is given is a real one: the timeline's 3-character floor
            // (chk_deal_note_body) applies to it like any other.
            requireNote(note, "A note needs at least 3 characters");
        }

        deal.setStatus(rule.to());
        stampDecision(deal, actor, previous, rule.to());
        return previous;
    }

    /**
     * May this actor change the deal's <em>content</em>?
     *
     * <p>The agent who created it (or was added to it) owns the answers and may correct them; a
     * decider of the deal's scope may correct them too. Both only while the deal is open
     * ({@link #OPEN_STATUSES}). Nobody else — including ROOT, which reads and deletes but does not
     * author a firm's compliance records.
     */
    public void assertEditable(Deal deal, UserPrincipal actor, Long dealFirmId) {
        assertActor(deal, actor, dealFirmId, Who.EDITOR);
        if (!canEditContent(deal.getStatus(), actor.role())) {
            throw new BadRequestException("A deal in " + deal.getStatus() + " cannot be edited"
                    + " — allowed from: " + OPEN_STATUSES + ". Reopen it first.");
        }
    }

    /**
     * Whether the counterparty's structure may be changed on a deal in this state - the purchaser
     * on a sale, the vendor on a purchase.
     *
     * <p>Only once the deal has closed as completed, and only while it stays there. The
     * counterparty is not part of the compliance sign-off — it never feeds risk or readiness — so
     * CLOSED, which locks the client's side, is exactly when this one opens. A deal closed as not
     * completed has no counterparty to record, and one taken back to VERIFIED keeps what was
     * recorded but cannot change it until it is closed as completed again.
     */
    public static boolean canEditCounterparty(DealStatus status, Boolean propertySold) {
        return status == DealStatus.CLOSED && Boolean.TRUE.equals(propertySold);
    }

    /**
     * The write gate for the counterparty's structure and its documents: the same people as
     * {@link #assertEditable}, with {@link #canEditCounterparty} in place of the content-status rule.
     */
    public void assertCounterpartyEditable(Deal deal, UserPrincipal actor, Long dealFirmId) {
        assertActor(deal, actor, dealFirmId, Who.EDITOR);
        if (!canEditCounterparty(deal.getStatus(), deal.getPropertySold())) {
            String party = deal.getTransactionType() == TransactionType.PURCHASE ? "vendor" : "purchaser";
            String done = deal.getTransactionType() == TransactionType.PURCHASE ? "purchased" : "sold";
            throw new BadRequestException("The " + party + " can only be recorded on a deal closed as " + done
                    + " — this one is " + deal.getStatus()
                    + (deal.getStatus() == DealStatus.CLOSED ? " as not " + done : "") + ".");
        }
    }

    /**
     * Whether this role may add documents to a deal in this status: the same open window as
     * editing, for every role that writes deals. Nobody adds to a VERIFIED or CLOSED deal: that
     * would put new evidence under a sign-off that never saw it.
     */
    public static boolean canUploadDocuments(DealStatus status, Role role) {
        return canEditContent(status, role);
    }

    /**
     * The write gate for adding a document to a deal (and any owner a scan creates from it).
     *
     * <p>Scope is read scope, so the same people who can open the deal are the ones considered.
     * The status rule is {@link #canUploadDocuments}. ROOT reads every firm but authors none of
     * their records, so it is refused here as it is in {@link #assertEditable}.
     */
    public void assertCanUploadDocuments(Deal deal, UserPrincipal actor, Long dealFirmId) {
        assertCanRead(deal, actor, dealFirmId);
        if (!writesDeals(actor.role())) {
            throw new ForbiddenException("Only staff of the deal's firm may add documents");
        }
        assertBranchWritable(deal);
        if (!canUploadDocuments(deal.getStatus(), actor.role())) {
            throw new BadRequestException("Documents cannot be added to a deal in " + deal.getStatus()
                    + " — allowed from: " + OPEN_STATUSES + ". Reopen it first.");
        }
    }

    /**
     * The decider check on its own, for a caller that must authorise before it does anything
     * else with the deal. {@link #transition} runs the same check; this exists so a path that
     * validates first (closing with a sale) cannot answer a stranger with the deal's details.
     */
    public void assertReviewer(Deal deal, UserPrincipal actor, Long dealFirmId) {
        assertActor(deal, actor, dealFirmId, Who.REVIEWER);
    }

    /**
     * Refuses any write to a deal whose branch is deactivated, whoever asks. Every gate in this
     * class that admits a write runs it; a service whose write is gated on read scope alone (a
     * comment, a CDD delay, a delete) calls it itself.
     */
    public void assertBranchWritable(Deal deal) {
        scope.assertBranchWritable(deal.getFirmBranchId());
    }

    /* ---------- who is who ---------- */

    /**
     * Deals are authored by level 3: AGENT, AGENT_PA. Authorship carries rights over the agent's
     * own deal — and one they have been added to — that the rest of their branch's deals do not
     * give them.
     */
    static boolean isDealAuthor(Role role) {
        return role == Role.AGENT || role == Role.AGENT_PA;
    }

    /**
     * Who may open a new deal: the authors and every decider. Level 2 creates on its own branch,
     * which {@code DealService.create} derives from them. Level 1 has no branch of its own, so it
     * must name one and it must belong to its firm. ROOT is absent because it has no firm either,
     * AUDIT because it writes nothing anywhere, and FINANCE because deals are outside its role.
     */
    static boolean canCreateDeal(Role role) {
        return isDealAuthor(role) || isDecider(role);
    }

    /**
     * The roles that decide deals — verify, hold, revert, reopen, close, rate the risk, build the
     * ownership structure, mark assurance. Level 1 across its firm; level 2 within its branch.
     * {@link #assertActor} holds each to its own scope.
     */
    public static boolean isDecider(Role role) {
        return role.isFirmLevel() || role.isBranchManager();
    }

    /** Every role that changes deals at all: the authors and the deciders. */
    private static boolean writesDeals(Role role) {
        return isDealAuthor(role) || isDecider(role);
    }

    /* ---------- read scope ---------- */

    /**
     * Read scope:
     *   AGENT / AGENT_PA           → own deals, and deals they have been added to, in the branch
     *                                they are working in
     *   ADMIN / SALES_MANAGER /
     *     AUDIT                    → any deal in their branch (AUDIT reads only — see AuditReadOnlyFilter)
     *   AML_COMPLIANCE_OFFICER /
     *     AML_SUPPORT_OFFICER /
     *     SENIOR_MANAGER           → any deal in their firm
     *   ROOT                       → all deals
     *   FINANCE                    → none; deals are outside its section
     */
    public void assertCanRead(Deal deal, UserPrincipal actor, Long branchFirmId) {
        switch (actor.role()) {
            case AGENT, AGENT_PA -> {
                // Their own deal, or one they have been added to. Additive only: without a grant
                // this is the same check it has always been.
                if (!actor.id().equals(deal.getCreatedByUserId()) && !isGranted(deal, actor)) {
                    throw new ForbiddenException("Not your deal");
                }
                // And only while they work in the deal's branch. Authorship and grants are never
                // revoked when a user is moved, so without this an agent moved to another firm
                // (NV-07) or another branch (audit finding 31) kept the deals they left behind.
                assertSameFirm(actor, branchFirmId);
                assertSameBranch(actor, deal);
            }
            case ADMIN, SALES_MANAGER, AUDIT -> assertSameBranch(actor, deal);
            case AML_COMPLIANCE_OFFICER, AML_SUPPORT_OFFICER, SENIOR_MANAGER -> {
                if (branchFirmId == null || !branchFirmId.equals(actor.realEstateFirmId())) {
                    throw new ForbiddenException("Not your firm's deal");
                }
            }
            case ROOT -> { /* all access */ }
            // Stated rather than left to fall through this switch, which would have granted
            // everything.
            case FINANCE -> throw new ForbiddenException("Deals are outside the finance role");
        }
    }

    /* ---------- internals ---------- */

    private void assertActor(Deal deal, UserPrincipal actor, Long dealFirmId, Who who) {
        Role role = actor.role();
        if (role.isFirmLevel()) {
            assertSameFirm(actor, dealFirmId);
            assertBranchWritable(deal);
            return;
        }
        if (role.isBranchManager()) {
            // Level 2 decides for its own branch and no other. The firm check rides along so a
            // branch id can never be the only thing standing between two reporting entities.
            assertSameFirm(actor, dealFirmId);
            assertSameBranch(actor, deal);
            assertBranchWritable(deal);
            return;
        }
        if (who == Who.EDITOR && isDealAuthor(role)) {
            // Same widening as assertCanRead. An agent added to a colleague's deal who could open
            // it but not touch it could not actually work it, which is the whole point of adding
            // them.
            if (!actor.id().equals(deal.getCreatedByUserId()) && !isGranted(deal, actor)) {
                throw new ForbiddenException("Not your deal");
            }
            // Same firm and branch binding as assertCanRead.
            assertSameFirm(actor, dealFirmId);
            assertSameBranch(actor, deal);
            assertBranchWritable(deal);
            return;
        }
        throw new ForbiddenException(who == Who.EDITOR
                ? "Only the agent working this deal, a branch admin or sales manager of its branch, or a "
                  + "compliance officer or senior manager of the firm may change it"
                : "Only a branch admin or sales manager of the deal's branch, or a compliance officer or "
                  + "senior manager of the firm, may do this");
    }

    /**
     * Whether this actor has been let onto this deal explicitly.
     *
     * <p>Only ever consulted after the ordinary rule has already said no, so a deal someone can
     * reach anyway costs no query.
     */
    private boolean isGranted(Deal deal, UserPrincipal actor) {
        return deal.getId() != null && dealUsers.existsByDealIdAndUserId(deal.getId(), actor.id());
    }

    private void assertSameFirm(UserPrincipal actor, Long dealFirmId) {
        if (dealFirmId == null || !dealFirmId.equals(actor.realEstateFirmId())) {
            throw new ForbiddenException("Not your firm's deal");
        }
    }

    private static void assertSameBranch(UserPrincipal actor, Deal deal) {
        if (actor.firmBranchId() == null || !actor.firmBranchId().equals(deal.getFirmBranchId())) {
            throw new ForbiddenException("Not your branch's deal");
        }
    }

    /**
     * decided_by / decided_at record the compliance sign-off, so only VERIFIED sets them.
     * CLOSED follows verification and keeps the stamp; anything else has left the verified line,
     * where a stamp would claim a sign-off that no longer stands.
     *
     * <p>Coming back from CLOSED is the exception, and it needs {@code previous} to see it. That
     * edge lands on VERIFIED without being a verification — the deal was signed off before it was
     * closed — so re-stamping would credit whoever undid the closure with the original sign-off
     * and lose the person who actually made it.
     */
    private void stampDecision(Deal deal, UserPrincipal actor, DealStatus previous, DealStatus target) {
        if (target == DealStatus.VERIFIED) {
            if (previous == DealStatus.CLOSED) return;   // the stamp it already carries is the true one
            deal.setDecidedByUserId(actor.id());
            deal.setDecidedAt(Instant.now());
        } else if (target != DealStatus.CLOSED) {
            deal.setDecidedByUserId(null);
            deal.setDecidedAt(null);
        }
    }

    private void requireNote(String note, String message) {
        if (note == null || note.trim().length() < 3) {
            throw new BadRequestException(message + " (min 3 characters)");
        }
    }

    private static String past(DealAction a) {
        return switch (a) {
            case SUBMIT -> "submitted for review";
            case HOLD   -> "put on hold";
            case RESUME -> "resumed for review";
            case VERIFY -> "verified";
            case CLOSE  -> "closed";
            case REVERT -> "reverted";
            case REOPEN -> "reopened";
            case UNCLOSE -> "reopened from closed";
        };
    }
}
