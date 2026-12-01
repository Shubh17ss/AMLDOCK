package nz.amldock.deal;

import jakarta.validation.Valid;
import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.client.dto.ClientInput;
import nz.amldock.deal.dto.CreateDealRequest;
import nz.amldock.deal.dto.DealDto;
import nz.amldock.common.web.PageRequests;
import nz.amldock.common.web.PageResponse;
import nz.amldock.deal.dto.DealListItemDto;
import nz.amldock.deal.dto.DealSummaryDto;
import nz.amldock.deal.dto.NoteRequest;
import nz.amldock.deal.dto.OptionalNoteRequest;
import nz.amldock.deal.dto.CloseDealRequest;
import nz.amldock.deal.dto.OverrideRequest;
import nz.amldock.deal.dto.SaleDto;
import nz.amldock.deal.dto.RiskAssessmentDto;
import nz.amldock.deal.dto.RiskOverrideRequest;
import nz.amldock.deal.dto.UpdateDealRequest;
import nz.amldock.deal.readiness.Readiness;
import nz.amldock.deal.monitoring.dto.StatusMoveDto;
import nz.amldock.dealnote.dto.DealNoteDto;
import nz.amldock.property.dto.PropertyInput;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/deals")
public class DealController {

    /**
     * Who may reach an editing or submission endpoint at all.
     *
     * <p>Wider than the roles that may actually succeed — {@code DealLifecycleService} decides
     * that, scoped to the deal's own firm and its current status. These annotations only keep
     * roles with no business here from getting as far as asking.
     *
     * <p>Compliance officers and senior managers are included because they may correct a NEW
     * deal on the broker's behalf rather than bounce it back over a typo.
     */
    private static final String EDITOR_ROLES =
            "hasAnyRole('AGENT','AGENT_PA','ADMIN','AML_COMPLIANCE_OFFICER','AML_SUPPORT_OFFICER','SENIOR_MANAGER')";

    /** Firm-level reviewers. A deal is not assigned to one of them — any will do. */
    private static final String REVIEWER_ROLES =
            "hasAnyRole('AML_COMPLIANCE_OFFICER','AML_SUPPORT_OFFICER','SENIOR_MANAGER')";

    private final DealService deals;
    private final DealListService dealList;
    private final AuditService audit;

    public DealController(DealService deals, DealListService dealList, AuditService audit) {
        this.deals = deals;
        this.dealList = dealList;
        this.audit = audit;
    }

    /**
     * One page of the deals the caller may read. Filtering, search and ordering run in SQL, so a
     * request costs the same whatever the size of the firm. Dashboards read {@link #summary}.
     *
     * @param q    contains-match on reference, client name or property address
     * @param transactionType SALE (vendor client) or PURCHASE (purchaser client); both when absent
     * @param sort {@code createdAt} (default) or {@code updatedAt}, newest first
     */
    @GetMapping
    public PageResponse<DealListItemDto> list(@RequestParam(required = false) DealStatus status,
                                              @RequestParam(required = false) Long firmId,
                                              @RequestParam(required = false) Long branchId,
                                              @RequestParam(required = false) String q,
                                              @RequestParam(required = false) TransactionType transactionType,
                                              @RequestParam(defaultValue = "createdAt") String sort,
                                              @RequestParam(required = false) Integer page,
                                              @RequestParam(required = false) Integer size) {
        DealListQuery.Sort order = "updatedAt".equals(sort) ? DealListQuery.Sort.UPDATED_AT : DealListQuery.Sort.CREATED_AT;
        return dealList.list(status, firmId, branchId, q, transactionType, order, PageRequests.of(page, size));
    }

    /** Per-status counts, value sums and oldest waits for the role dashboards. */
    @GetMapping("/summary")
    public DealSummaryDto summary(@RequestParam(required = false) Long firmId,
                                  @RequestParam(required = false) Long branchId) {
        return dealList.summary(firmId, branchId);
    }

    @GetMapping("/{id}")
    public DealDto get(@DealRef("id") Long id) {
        return deals.get(id);
    }

    /**
     * Wider than the roles that author a deal — see {@code DealLifecycleService.canCreateDeal}.
     * Creating one is not the same grant as editing, submitting or deleting it.
     */
    @PostMapping
    @PreAuthorize("hasAnyRole('AGENT','AGENT_PA','ADMIN','SALES_MANAGER',"
            + "'AML_COMPLIANCE_OFFICER','AML_SUPPORT_OFFICER','SENIOR_MANAGER')")
    public DealDto create(@Valid @RequestBody CreateDealRequest req) {
        Deal d = deals.create(req);
        audit.record(AuditAction.DEAL_CREATED, "Deal", d.getId(),
                "Created deal " + d.getReference());
        return deals.toDtoAfterMutation(d);
    }

    @PatchMapping("/{id}")
    @PreAuthorize(EDITOR_ROLES)
    public DealDto update(@DealRef("id") Long id, @Valid @RequestBody UpdateDealRequest req) {
        Deal d = deals.update(id, req);
        return deals.toDtoAfterMutation(d);
    }

    @PatchMapping("/{id}/property")
    @PreAuthorize(EDITOR_ROLES)
    public DealDto updateProperty(@DealRef("id") Long id, @RequestBody PropertyInput input) {
        deals.updateProperty(id, input);
        return deals.get(id);
    }

    @PatchMapping("/{id}/client")
    @PreAuthorize(EDITOR_ROLES)
    public DealDto updateClient(@DealRef("id") Long id, @Valid @RequestBody ClientInput input) {
        deals.updateClient(id, input);
        return deals.get(id);
    }

    /**
     * ROOT deletes anything; a firm's compliance officer or senior manager deletes within their
     * own firm; the deal's author deletes only their own, and only while it is NEW.
     * {@code DealService.assertCanDelete} draws those lines — this annotation only decides who
     * gets as far as asking.
     */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('ROOT','SENIOR_MANAGER','AML_COMPLIANCE_OFFICER','AML_SUPPORT_OFFICER','AGENT','AGENT_PA','ADMIN')")
    public ResponseEntity<Void> delete(@DealRef("id") Long id) {
        deals.delete(id);
        return ResponseEntity.noContent().build();
    }

    /* ---------- lifecycle ---------- */
    // One endpoint per verb rather than a generic /transition taking a target status. @PreAuthorize
    // is per-method, so a generic endpoint would need the union of every role and then re-check
    // inside — which is exactly how the annotation and the service drift apart. A generic endpoint
    // accepting an arbitrary target is also what /override already is, and that is deliberately
    // senior-manager-only.

    @PostMapping("/{id}/submit")
    @PreAuthorize(EDITOR_ROLES)
    public DealDto submit(@DealRef("id") Long id) {
        var r = deals.act(id, DealAction.SUBMIT, null);
        audit.record(AuditAction.DEAL_SUBMITTED_FOR_REVIEW, "Deal", r.deal().getId(),
                "Deal " + r.deal().getReference() + " submitted to compliance for review");
        return deals.toDtoAfterMutation(r.deal());
    }

    @PostMapping("/{id}/hold")
    @PreAuthorize(REVIEWER_ROLES)
    public DealDto hold(@DealRef("id") Long id, @Valid @RequestBody NoteRequest req) {
        var r = deals.act(id, DealAction.HOLD, req.note());
        audit.record(AuditAction.DEAL_PUT_ON_HOLD, "Deal", r.deal().getId(),
                "Deal " + r.deal().getReference() + " put on hold from " + r.previousStatus());
        return deals.toDtoAfterMutation(r.deal());
    }

    /** Takes an on-hold deal back into review, without sending it to the broker. */
    @PostMapping("/{id}/resume")
    @PreAuthorize(REVIEWER_ROLES)
    public DealDto resume(@DealRef("id") Long id, @Valid @RequestBody NoteRequest req) {
        var r = deals.act(id, DealAction.RESUME, req.note());
        audit.record(AuditAction.DEAL_RESUMED, "Deal", r.deal().getId(),
                "Deal " + r.deal().getReference() + " resumed for review from " + r.previousStatus());
        return deals.toDtoAfterMutation(r.deal());
    }

    @PostMapping("/{id}/verify")
    @PreAuthorize(REVIEWER_ROLES)
    public DealDto verify(@DealRef("id") Long id,
                          @Valid @RequestBody(required = false) OptionalNoteRequest req) {
        // The note is optional: no body, a null note and a blank one all verify without one.
        String note = req == null || req.note() == null || req.note().isBlank() ? null : req.note().trim();
        var r = deals.act(id, DealAction.VERIFY, note);
        audit.record(AuditAction.DEAL_VERIFIED, "Deal", r.deal().getId(),
                "Deal " + r.deal().getReference() + " verified");
        return deals.toDtoAfterMutation(r.deal());
    }

    /**
     * Closes a deal, recording what it finished as.
     *
     * <p>The one status route that carries something other than a note. Closing used to take no
     * body, which recorded that a file ended without recording what it ended as — and whether the
     * property sold, and for how much, is the fact transaction monitoring is built on.
     */
    @PostMapping("/{id}/close")
    @PreAuthorize(REVIEWER_ROLES)
    public DealDto close(@DealRef("id") Long id, @Valid @RequestBody CloseDealRequest req) {
        var r = deals.closeWithSale(id, req);
        audit.record(AuditAction.DEAL_CLOSED, "Deal", r.deal().getId(),
                "Deal " + r.deal().getReference() + " closed — "
                        + (Boolean.TRUE.equals(r.deal().getPropertySold()) ? "property sold" : "property not sold"));
        return deals.toDtoAfterMutation(r.deal());
    }

    /**
     * Takes a closed deal back to verified so its sale detail can be corrected.
     *
     * <p>Not {@code reopen}, which lands in REVIEW because a reopened sign-off is compliance's to
     * redo. Nothing about the verification is in question here; the answers recorded on the way
     * out are, and correcting them means closing again.
     */
    @PostMapping("/{id}/unclose")
    @PreAuthorize(REVIEWER_ROLES)
    public DealDto unclose(@DealRef("id") Long id, @Valid @RequestBody NoteRequest req) {
        var r = deals.act(id, DealAction.UNCLOSE, req.note());
        audit.record(AuditAction.DEAL_UNCLOSED, "Deal", r.deal().getId(),
                "Deal " + r.deal().getReference() + " reopened from closed");
        return deals.toDtoAfterMutation(r.deal());
    }

    /** What the deal finished as. Readable by anyone who may read the deal. */
    @GetMapping("/{id}/sale")
    public SaleDto sale(@DealRef("id") Long id) {
        return deals.sale(id);
    }

    /**
     * Sends a deal back to the broker for changes.
     *
     * <p>A compliance decision, and only theirs: a submitted deal is already being worked on, so
     * there is no window in which the broker could pull it back unnoticed. The annotation is the
     * wider editor set only so the rejection comes from the lifecycle service, which can say why.
     */
    @PostMapping("/{id}/revert")
    @PreAuthorize(EDITOR_ROLES)
    public DealDto revert(@DealRef("id") Long id, @Valid @RequestBody NoteRequest req) {
        var r = deals.act(id, DealAction.REVERT, req.note());
        audit.record(AuditAction.DEAL_REVERTED, "Deal", r.deal().getId(),
                "Deal " + r.deal().getReference() + " reverted to NEW from " + r.previousStatus());
        return deals.toDtoAfterMutation(r.deal());
    }

    /**
     * Puts a verified deal back in front of compliance for changes.
     *
     * <p>The counterpart to verify, and it only exists because verify now writes a
     * {@code DealVersion} first. What was signed off is a copy, so reopening changes nothing about
     * it — which is the difference between this and simply unlocking VERIFIED for editing.
     *
     * <p>REVIEWER_ROLES rather than the wider editor set: taking back a sign-off is the same
     * decision as giving one, and belongs to the same people.
     */
    @PostMapping("/{id}/reopen")
    @PreAuthorize(REVIEWER_ROLES)
    public DealDto reopen(@DealRef("id") Long id, @Valid @RequestBody NoteRequest req) {
        var r = deals.act(id, DealAction.REOPEN, req.note());
        audit.record(AuditAction.DEAL_REOPENED, "Deal", r.deal().getId(),
                "Deal " + r.deal().getReference() + " reopened for changes from " + r.previousStatus());
        return deals.toDtoAfterMutation(r.deal());
    }

    @PostMapping("/{id}/override")
    @PreAuthorize("hasRole('SENIOR_MANAGER')")
    public DealDto override(@DealRef("id") Long id, @Valid @RequestBody OverrideRequest req) {
        DealService.OverrideResult result = deals.override(id, req.targetStatus(), req.reason());
        audit.record(AuditAction.DEAL_OVERRIDDEN, "Deal", result.deal().getId(),
                "Deal " + result.deal().getReference()
                        + " overridden: " + result.previousStatus() + " → " + req.targetStatus());
        return deals.toDtoAfterMutation(result.deal());
    }

    /* ---------- the risk position ---------- */
    // Read is open to anyone who may read the deal — the workings are the part worth showing
    // widely, since a rating nobody outside compliance can account for is what this replaced.
    // Both writes are REVIEWER_ROLES, and DealService re-checks against the deal's own firm:
    // @PreAuthorize cannot see which firm a deal belongs to, so on its own it would let a
    // compliance officer of one firm rate another's deals.

    @GetMapping("/{id}/risk")
    public RiskAssessmentDto risk(@DealRef("id") Long id) {
        return deals.risk(id);
    }

    @PostMapping("/{id}/risk/approve")
    @PreAuthorize(REVIEWER_ROLES)
    public RiskAssessmentDto approveRisk(@DealRef("id") Long id) {
        return deals.approveRisk(id);
    }

    /**
     * Manually overrides the risk band.
     *
     * <p>Not SENIOR_MANAGER-only, unlike {@code /override}. That one overrules the lifecycle —
     * it can put a deal into any status from any other — whereas this is a compliance judgement
     * about a compliance figure, and rating a deal is what an AML compliance officer is for. The
     * audit line records both ratings either way.
     */
    @PostMapping("/{id}/risk/override")
    @PreAuthorize(REVIEWER_ROLES)
    public RiskAssessmentDto overrideRisk(@DealRef("id") Long id,
                                          @Valid @RequestBody RiskOverrideRequest req) {
        return deals.overrideRisk(id, req.rating(), req.comment());
    }

    /* ---------- delay CDD ---------- */
    // Every role but the auditor and finance. DealService repeats the check against the deal's
    // own branch and refuses a verified or closed deal.

    @PostMapping("/{id}/cdd-delay")
    @PreAuthorize("!hasAnyRole('AUDIT','FINANCE')")
    public DealDto delayCdd(@DealRef("id") Long id) {
        return deals.toDtoAfterMutation(deals.setCddDelayed(id, true));
    }

    @DeleteMapping("/{id}/cdd-delay")
    @PreAuthorize("!hasAnyRole('AUDIT','FINANCE')")
    public DealDto undoCddDelay(@DealRef("id") Long id) {
        return deals.toDtoAfterMutation(deals.setCddDelayed(id, false));
    }

    /* ---------- notes timeline ---------- */
    // No @PreAuthorize: a note is exactly as readable and writable as the deal it belongs to, and
    // DealService runs assertCanRead on both paths. Annotating by role here would be a second,
    // coarser rule that could only disagree with the first.

    @GetMapping("/{id}/notes")
    public List<DealNoteDto> notes(@DealRef("id") Long id) {
        return deals.notes(id);
    }

    /**
     * Whether the deal could be verified right now, and what is missing if not. Read-only and
     * unannotated for the same reason as the notes: DealService runs assertCanRead. The verify
     * and override endpoints enforce the same answer, so this only lets the dialog say it first.
     */
    /**
     * Every move between Verified and Closed, newest first, with the figures each was made at.
     * Unannotated like the notes: DealService runs assertCanRead.
     */
    @GetMapping("/{id}/transaction-monitoring")
    public List<StatusMoveDto> transactionMonitoring(@DealRef("id") Long id) {
        return deals.transactionMonitoring(id);
    }

    /**
     * Adds or corrects the note on one move; a blank note clears it. Reviewers only, as for the
     * close and unclose that write the note in the first place. Returns the refreshed history.
     */
    @PatchMapping("/{id}/transaction-monitoring/{moveId}/note")
    @PreAuthorize(REVIEWER_ROLES)
    public List<StatusMoveDto> editMoveNote(@DealRef("id") Long id, @PathVariable Long moveId,
                                            @Valid @RequestBody OptionalNoteRequest req) {
        var r = deals.editMoveNote(id, moveId, req.note());
        audit.record(AuditAction.DEAL_MOVE_NOTE_EDITED, "Deal", r.deal().getId(),
                "Transaction note on deal " + r.deal().getReference() + " changed from \""
                        + (r.previousNote() == null ? "" : r.previousNote()) + "\" to \""
                        + (req.note() == null ? "" : req.note().trim()) + "\"");
        return deals.transactionMonitoring(id);
    }

    @GetMapping("/{id}/verification-readiness")
    public Readiness verificationReadiness(@DealRef("id") Long id) {
        return deals.verificationReadiness(id);
    }

    @PostMapping("/{id}/notes")
    public List<DealNoteDto> addNote(@DealRef("id") Long id, @Valid @RequestBody NoteRequest req) {
        Deal d = deals.comment(id, req.note());
        audit.record(AuditAction.DEAL_NOTE_ADDED, "Deal", d.getId(),
                "Note added to deal " + d.getReference());
        return deals.notes(id);
    }
}
