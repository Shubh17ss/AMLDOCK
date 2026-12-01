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
 * <p>Every transition goes through {@link #transition}, so {@link #RULES} is the only place a
 * status changes — apart from {@link #override}, which sits outside the table on purpose. That
 * is the whole design: a new state or a new verb is a row, not another method carrying its own
 * half-remembered checks.
 *
 * <p><b>Firm scope.</b> Every entry point takes the deal's firm id and checks it. The version
 * this replaces checked the actor's <em>role</em> and nothing else on the decision paths, which
 * let a compliance officer of one reporting entity act on another's deals by id.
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

    /** Who a rule admits. Both are additionally scoped to the deal's own firm. */
    private enum Who {
        /** The broker who created it (AGENT / AGENT_PA / ADMIN), or any AMLCO / SM of the firm. */
        EDITOR,
        /** AMLCO / SENIOR_MANAGER of the firm. */
        REVIEWER
    }

    private record Rule(Set<DealStatus> from, DealStatus to, Who who, boolean noteRequired) {}

    /**
     * The transition table.
     *
     * <pre>
     *                  ┌──────────reopen──────────┐
     *                  ▼                          │
     * NEW ──submit──▶ REVIEW ──verify──▶ VERIFIED ──close──▶ CLOSED
     *  ▲                │                    ▲                │
     *  │                ▲ └──hold──▶ ON_HOLD └─────unclose────┘
     *  │                └──resume───────┤
     *  └──────revert────┴───────────────┘
     * </pre>
     *
     * <p>There is no staging status between the broker and compliance: submitting hands the deal
     * straight to review, because a queue nobody works from is not a state.
     *
     * <p>ON_HOLD is the only negative outcome. It has two exits: back to NEW when the broker has
     * to change something, or RESUME straight to REVIEW when compliance was only waiting on
     * something and can carry on themselves. Resuming takes a note, so the record says why.
     *
     * <p>UNCLOSE is the way back from CLOSED, and it lands on VERIFIED rather than REVIEW because
     * nothing about the verification is in question — what a reviewer comes back for is the sale
     * detail recorded on the way out, and correcting that means closing again. It is the one edge
     * that reaches VERIFIED without being a sign-off, which is why {@code stampDecision} and
     * {@code DealVersionService.snapshotIfVerified} both have to know where it came from. That is
     * safe only because nothing reaches CLOSED except from VERIFIED, overrides included.
     *
     * <p>REOPEN is the one edge that was long absent, and it is here now only because verifying
     * writes a {@link nz.amldock.deal.version.DealVersion} first. The objection to it was never
     * that compliance should not be able to correct a verified deal — it was that correcting one
     * silently rewrites the evidence behind a sign-off. Snapshotting answers that: the sign-off
     * points at a copy, so the live deal is free to move. It lands in REVIEW rather than NEW
     * because the work is compliance's to finish, not the broker's to redo.
     */
    private static final Map<DealAction, Rule> RULES = Map.of(
        DealAction.SUBMIT, new Rule(EnumSet.of(DealStatus.NEW),      DealStatus.REVIEW,   Who.EDITOR,   false),
        DealAction.HOLD,   new Rule(EnumSet.of(DealStatus.REVIEW),   DealStatus.ON_HOLD,  Who.REVIEWER, true),
        DealAction.RESUME, new Rule(EnumSet.of(DealStatus.ON_HOLD),  DealStatus.REVIEW,   Who.REVIEWER, true),
        // Optional since the readiness check: the system now checks what a verify note used to
        // be asked to vouch for, so the reviewer adds one only when there is something to say.
        DealAction.VERIFY, new Rule(EnumSet.of(DealStatus.REVIEW),   DealStatus.VERIFIED, Who.REVIEWER, false),
        DealAction.CLOSE,  new Rule(EnumSet.of(DealStatus.VERIFIED), DealStatus.CLOSED,   Who.REVIEWER, false),
        DealAction.REOPEN, new Rule(EnumSet.of(DealStatus.VERIFIED), DealStatus.REVIEW,   Who.REVIEWER, true),
        DealAction.UNCLOSE, new Rule(EnumSet.of(DealStatus.CLOSED), DealStatus.VERIFIED, Who.REVIEWER, true),
        DealAction.REVERT, new Rule(EnumSet.of(DealStatus.REVIEW,
                                               DealStatus.ON_HOLD),  DealStatus.NEW,      Who.REVIEWER, true));

    /** The only status in which the broker who authored a deal may still change it. */
    public static final DealStatus EDITABLE_STATUS = DealStatus.NEW;

    /**
     * The statuses a firm-level reviewer may change a deal's content in.
     *
     * <p>Wider than the author's single status, because these are the states in which the
     * deal is <em>sitting with compliance</em>: under review, or parked. A
     * reviewer working through an ownership structure has to be able to correct and remove
     * what they find, and bouncing the deal back to the broker to fix a typo is not a
     * workflow, it is an obstacle.
     *
     * <p>VERIFIED and CLOSED are deliberately absent. Those carry a compliance sign-off, and
     * quietly editing the evidence underneath one would make the sign-off untrue. Reverting
     * or overriding first puts that decision on the record, which is the point.
     */
    public static final Set<DealStatus> REVIEWER_EDITABLE_STATUSES = EnumSet.of(
            DealStatus.NEW, DealStatus.REVIEW, DealStatus.ON_HOLD);

    /** Whether this actor may change the content of a deal in this status. */
    public static boolean canEditContent(DealStatus status, Role role) {
        return isDecider(role)
                ? REVIEWER_EDITABLE_STATUSES.contains(status)
                : status == EDITABLE_STATUS;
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
     * <p>Two groups, and they differ twice over. The broker who created it owns the answers
     * and may correct them, but only while the deal is still theirs — once submitted it is
     * someone else's to work on. An AMLCO or senior manager of the firm may correct them
     * throughout the states where the deal sits with compliance, because that is when they
     * are doing the work. Nobody else — including ROOT, which reads and deletes but does not
     * author a firm's compliance records.
     *
     * <p>The error names the statuses open to <em>this</em> actor. A reviewer told "only NEW
     * deals may be edited" would reasonably conclude the feature was broken.
     */
    public void assertEditable(Deal deal, UserPrincipal actor, Long dealFirmId) {
        assertActor(deal, actor, dealFirmId, Who.EDITOR);
        if (!canEditContent(deal.getStatus(), actor.role())) {
            String allowed = isDecider(actor.role())
                    ? REVIEWER_EDITABLE_STATUSES.toString()
                    : "[" + EDITABLE_STATUS + "]";
            throw new BadRequestException("A deal in " + deal.getStatus() + " cannot be edited"
                    + " — allowed from: " + allowed + ". Revert it first.");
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
     * Whether this role may add documents to a deal in this status.
     *
     * <p>Wider than {@link #canEditContent} on purpose. The broker (author or granted agent) adds
     * evidence while the deal is still theirs, NEW. Everyone else who sees the deal from the
     * branch or the firm (branch ADMIN, SALES_MANAGER, AMLCO, SENIOR_MANAGER) may add evidence
     * throughout the states where it sits with compliance. Nobody adds to a VERIFIED or CLOSED
     * deal: that would put new evidence under a sign-off that never saw it.
     */
    public static boolean canUploadDocuments(DealStatus status, Role role) {
        return switch (role) {
            case AGENT, AGENT_PA -> status == EDITABLE_STATUS;
            case ADMIN, SALES_MANAGER, AML_COMPLIANCE_OFFICER, AML_SUPPORT_OFFICER, SENIOR_MANAGER ->
                    REVIEWER_EDITABLE_STATUSES.contains(status);
            case ROOT, AUDIT, FINANCE -> false;
        };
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
        if (actor.role() == Role.ROOT || actor.role() == Role.AUDIT) {
            throw new ForbiddenException("Only staff of the deal's firm may add documents");
        }
        assertBranchWritable(deal);
        if (!canUploadDocuments(deal.getStatus(), actor.role())) {
            String allowed = actor.role() == Role.AGENT || actor.role() == Role.AGENT_PA
                    ? "[" + EDITABLE_STATUS + "]"
                    : REVIEWER_EDITABLE_STATUSES.toString();
            throw new BadRequestException("Documents cannot be added to a deal in " + deal.getStatus()
                    + " — allowed from: " + allowed + ". Revert it first.");
        }
    }

    /**
     * SENIOR_MANAGER-only force transition, deliberately outside the table above.
     *
     * <p>With no rejected state and no path out of VERIFIED or CLOSED, this is the only way to
     * correct a deal that ended up somewhere wrong.
     *
     * <p>It is not a way round the order, though: CLOSED is reachable only from VERIFIED, as it
     * is for everyone else. UNCLOSE trusts every CLOSED deal to have been signed off first.
     */
    public DealStatus override(Deal deal, UserPrincipal actor, DealStatus target,
                               Long dealFirmId, String reason) {
        if (actor.role() != Role.SENIOR_MANAGER) {
            throw new ForbiddenException("Only senior managers may override a deal's status");
        }
        assertSameFirm(actor, dealFirmId);
        assertBranchWritable(deal);
        if (target == null) {
            throw new BadRequestException("Target status is required");
        }
        requireNote(reason, "An override reason is required");

        DealStatus previous = deal.getStatus();
        if (previous == target) {
            throw new BadRequestException("Deal is already in status " + target);
        }
        // CLOSED means "verified, then finished", by every route. A deal forced into CLOSED from
        // anywhere else could be UNCLOSEd straight into VERIFIED with no readiness check, no
        // version and no sign-off.
        if (target == DealStatus.CLOSED && previous != DealStatus.VERIFIED) {
            throw new BadRequestException("Only a verified deal can be closed");
        }
        deal.setStatus(target);
        // A senior manager forcing CLOSED back to VERIFIED is the same move as UNCLOSE, so it
        // keeps the original sign-off for the same reason.
        stampDecision(deal, actor, previous, target);
        return previous;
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

    /* ---------- read scope — unchanged ---------- */

    /** Deals are authored by the branch-level deal creators: AGENT, AGENT_PA, ADMIN. */
    static boolean isDealAuthor(Role role) {
        return role == Role.AGENT || role == Role.AGENT_PA || role == Role.ADMIN;
    }

    /**
     * Who may open a new deal.
     *
     * <p>Deliberately wider than {@link #isDealAuthor} and deliberately separate from it. Authorship
     * carries rights that outlive creation — editing a NEW deal, submitting it, deleting one's own —
     * and a sales manager or compliance officer starting a file on a broker's behalf is not meant to
     * acquire those. Widening {@code isDealAuthor} instead would have granted all of them silently.
     *
     * <p>The branch-level roles create on their own branch, which {@code DealService.create} derives
     * from them. The firm-level roles have no branch of their own, so they must name one and it must
     * belong to their firm. ROOT is absent because it has no firm either, and AUDIT because it writes
     * nothing anywhere.
     */
    static boolean canCreateDeal(Role role) {
        return isDealAuthor(role)
                || role == Role.SALES_MANAGER
                || role.isComplianceOfficer()
                || role == Role.SENIOR_MANAGER;
    }

    /** Firm-level reviewers. A deal is no longer tied to one of them — any will do. */
    public static boolean isDecider(Role role) {
        return role.isComplianceOfficer() || role == Role.SENIOR_MANAGER;
    }

    /**
     * Read scope:
     *   AGENT / AGENT_PA           → own deals only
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
                // And only while they still work for the deal's firm. Authorship and grants are
                // never revoked when a user is moved, so without this an agent moved to another
                // firm kept reading the old firm's deals (NV-07).
                assertSameFirm(actor, branchFirmId);
            }
            case ADMIN, SALES_MANAGER, AUDIT -> {
                if (actor.firmBranchId() == null || !actor.firmBranchId().equals(deal.getFirmBranchId())) {
                    throw new ForbiddenException("Not your branch's deal");
                }
            }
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
        if (isDecider(actor.role())) {
            assertSameFirm(actor, dealFirmId);
            assertBranchWritable(deal);
            return;
        }
        if (who == Who.EDITOR && isDealAuthor(actor.role())) {
            // Same widening as assertCanRead. An agent added to a colleague's deal who could open
            // it but not touch it while it is NEW could not actually work it, which is the whole
            // point of adding them.
            if (!actor.id().equals(deal.getCreatedByUserId()) && !isGranted(deal, actor)) {
                throw new ForbiddenException("Not your deal");
            }
            // Same firm binding as assertCanRead (NV-07).
            assertSameFirm(actor, dealFirmId);
            assertBranchWritable(deal);
            return;
        }
        throw new ForbiddenException(who == Who.EDITOR
                ? "Only the broker who created this deal, or a compliance officer or senior manager "
                  + "of the firm, may change it"
                : "Only a compliance officer or senior manager of the firm may do this");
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
