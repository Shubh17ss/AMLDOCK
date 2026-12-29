package nz.amldock.notification;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.notification.dto.NotificationPreferenceDto;
import nz.amldock.notification.dto.NotificationPreferenceGridDto;
import nz.amldock.notification.dto.UpdateNotificationPreferencesRequest;
import nz.amldock.user.FirmMembership;
import nz.amldock.user.FirmMembershipRepository;
import nz.amldock.user.Role;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads and writes deal notification preferences, for the signed-in user and — for officers — for
 * anyone in their firm.
 *
 * <p>Reads synthesise a full grid rather than returning stored rows: a missing row is the normal
 * state, meaning the role default, so the API answers with the effective value and says whether it
 * was explicit. See {@link NotificationDefaults} for why absence rather than seeding.
 */
@Service
public class NotificationPreferenceService {

    private final DealNotificationPreferenceRepository preferences;
    private final FirmBranchRepository branches;
    private final UserRepository users;
    private final AuditService audit;
    private final FirmMembershipRepository memberships;

    public NotificationPreferenceService(DealNotificationPreferenceRepository preferences,
                                         FirmBranchRepository branches,
                                         UserRepository users,
                                         AuditService audit,
                                         FirmMembershipRepository memberships) {
        this.preferences = preferences;
        this.branches = branches;
        this.users = users;
        this.audit = audit;
        this.memberships = memberships;
    }

    /**
     * A user as placed in one reporting entity: the role and branch of their membership there.
     * Preferences are keyed by branch, so they always belong to one entity, and an officer serving
     * two has two grids — each answering for what they are in that entity.
     */
    /**
     * Where a user sits in one entity: their firm-level {@code role} (with no branch seats), or
     * their branch seats, each with its own role — one account may be an agent in one branch and
     * finance in another (V74). For a branch-seated user {@code role} is just the first seat's,
     * for display.
     */
    private record Placement(User user, Role role, Long firmId, Map<Long, Role> branchRoles) {
        static Placement of(User u, FirmMembership m) {
            return m.getFirmBranchId() == null
                    ? new Placement(u, m.getRole(), m.getRealEstateFirmId(), Map.of())
                    : new Placement(u, m.getRole(), m.getRealEstateFirmId(),
                            Map.of(m.getFirmBranchId(), m.getRole()));
        }

        boolean firmWide() {
            return branchRoles.isEmpty() && NotificationEligibility.isFirmWide(role);
        }

        /** The role this user holds for {@code branchId}'s deals, or null for none. */
        Role roleAt(Long branchId) {
            return firmWide() ? role : branchRoles.get(branchId);
        }
    }

    /** The caller as their session places them: the token's entity, every seat they hold in it. */
    private Placement me() {
        UserPrincipal p = currentPrincipal();
        User u = users.findById(p.id()).orElseThrow(() -> new NotFoundException("User not found"));
        if (p.realEstateFirmId() == null) return new Placement(u, p.role(), null, Map.of());
        return placementIn(u, p.realEstateFirmId()).orElseGet(() ->
                new Placement(u, p.role(), p.realEstateFirmId(),
                        p.firmBranchId() == null ? Map.of() : Map.of(p.firmBranchId(), p.role())));
    }

    /** {@code u} as a member of {@code firmId}; a user who is not one reads as missing. */
    private Placement in(User u, Long firmId) {
        return placementIn(u, firmId)
                .orElseThrow(() -> new NotFoundException("User " + u.getId() + " not found"));
    }

    private java.util.Optional<Placement> placementIn(User u, Long firmId) {
        List<FirmMembership> active = memberships.findByUserIdAndRealEstateFirmIdOrderByIdAsc(u.getId(), firmId)
                .stream().filter(FirmMembership::isActive).toList();
        if (active.isEmpty()) return java.util.Optional.empty();
        FirmMembership firmSeat = active.stream().filter(m -> m.getFirmBranchId() == null).findFirst().orElse(null);
        if (firmSeat != null) return java.util.Optional.of(Placement.of(u, firmSeat));
        Map<Long, Role> seats = new LinkedHashMap<>();
        active.forEach(m -> seats.put(m.getFirmBranchId(), m.getRole()));
        return java.util.Optional.of(new Placement(u, active.get(0).getRole(), firmId, seats));
    }

    /* ---------- reads ---------- */

    @Transactional(readOnly = true)
    public NotificationPreferenceGridDto forCurrentUser() {
        return grid(me());
    }

    /**
     * Everyone in a branch who could be notified, with their current toggles — the Settings matrix.
     *
     * <p>Scoped to one branch because that is the dimension the preferences turn on, and because
     * the sidebar already has a branch selected. A user × branch × event grid would be a third
     * dimension the UI has nowhere to put.
     */
    @Transactional(readOnly = true)
    public List<NotificationPreferenceGridDto> forBranch(Long branchId) {
        UserPrincipal actor = currentPrincipal();
        FirmBranch branch = branches.findById(branchId)
                .orElseThrow(() -> new NotFoundException("Branch " + branchId + " not found"));
        assertCanSeeFirm(actor, branch.getRealEstateFirmId());

        // Branch staff plus the firm-level officers above them: the same population the recipient
        // query considers for this branch, so the screen shows exactly who could be mailed.
        List<FirmMembership> rows = new ArrayList<>();
        for (FirmMembership m : memberships.findByFirmBranchIdOrderByUserIdAsc(branchId)) {
            if (m.isActive() && NotificationEligibility.isEligible(m.getRole())) rows.add(m);
        }
        for (FirmMembership m : memberships.findByRealEstateFirmIdOrderByUserIdAsc(branch.getRealEstateFirmId())) {
            if (m.isActive() && NotificationEligibility.isFirmWide(m.getRole())) rows.add(m);
        }
        Map<Long, User> byId = new HashMap<>();
        users.findAllById(rows.stream().map(FirmMembership::getUserId).toList())
                .forEach(u -> byId.put(u.getId(), u));
        List<Placement> candidates = rows.stream()
                .filter(m -> byId.containsKey(m.getUserId()))
                .map(m -> Placement.of(byId.get(m.getUserId()), m))
                .toList();

        return candidates.stream().map(u -> grid(u, List.of(branch))).toList();
    }

    /* ---------- writes ---------- */

    @Transactional
    public NotificationPreferenceGridDto updateForCurrentUser(
            UpdateNotificationPreferencesRequest req) {
        return apply(me(), req);
    }

    @Transactional
    public NotificationPreferenceGridDto updateForUser(
            Long userId, UpdateNotificationPreferencesRequest req) {
        UserPrincipal actor = currentPrincipal();
        User u = users.findById(userId)
                .orElseThrow(() -> new NotFoundException("User " + userId + " not found"));
        // The entity whose preferences are being set: the officer's own, or — for ROOT — the one
        // the first toggled branch belongs to, falling back to the user's home.
        Long firmId = actor.role() == Role.ROOT
                ? req.preferences().stream().findFirst()
                        .flatMap(e -> branches.findById(e.firmBranchId()))
                        .map(FirmBranch::getRealEstateFirmId)
                        .orElse(u.getRealEstateFirmId())
                : actor.realEstateFirmId();
        if (firmId == null) {
            throw new BadRequestException("The " + u.getRole() + " role does not receive deal notifications");
        }
        Placement target = in(u, firmId);
        assertCanAdminister(actor, target);
        return apply(target, req);
    }

    private NotificationPreferenceGridDto apply(Placement target,
                                                UpdateNotificationPreferencesRequest req) {
        Long actorId = currentPrincipal().id();
        assertNoRepeats(req.preferences());

        for (UpdateNotificationPreferencesRequest.Entry e : req.preferences()) {
            assertBranchInScope(target, e.firmBranchId());
            Role role = target.roleAt(e.firmBranchId());
            if (!NotificationEligibility.isEligible(role)) {
                throw new BadRequestException("The " + role + " role does not receive deal notifications");
            }

            DealNotificationPreference row = preferences
                    .findByAppUserIdAndFirmBranchIdAndEventType(
                            target.user().getId(), e.firmBranchId(), e.eventType())
                    .orElseGet(() -> {
                        DealNotificationPreference fresh = new DealNotificationPreference();
                        fresh.setAppUserId(target.user().getId());
                        fresh.setFirmBranchId(e.firmBranchId());
                        fresh.setEventType(e.eventType());
                        return fresh;
                    });
            row.setEnabled(e.enabled());
            row.setUpdatedByUserId(actorId);
            preferences.save(row);
        }

        audit.record(AuditAction.NOTIFICATION_PREFERENCE_UPDATED, "User", target.user().getId(),
                "Updated " + req.preferences().size() + " deal notification preference(s) for "
                        + target.user().getEmail());
        return grid(target);
    }

    /**
     * Each branch and event at most once. With every branch also checked against the user's own
     * below, that holds a request to the size of their grid, however long a list is sent
     * (audit finding 44) — and leaves no question which of two answers for one toggle wins.
     */
    private static void assertNoRepeats(List<UpdateNotificationPreferencesRequest.Entry> entries) {
        record Toggle(Long branchId, DealNotificationEvent event) {}
        Set<Toggle> seen = new HashSet<>();
        for (UpdateNotificationPreferencesRequest.Entry e : entries) {
            if (!seen.add(new Toggle(e.firmBranchId(), e.eventType()))) {
                throw new BadRequestException("The same notification setting is listed twice");
            }
        }
    }

    /* ---------- authorization ---------- */

    /**
     * Who may edit somebody else's notification preferences.
     *
     * <p>Deliberately <strong>not</strong> {@code UserService.assertCanManage}, which refuses to let
     * one firm-level user edit another. That rule protects an account-control surface — it stops a
     * compliance officer unseating a senior manager — and has no bearing here. Deciding who is
     * emailed about a deal is not an account change, and an officer needs to be able to quiet a
     * peer who is drowning in mail.
     */
    private void assertCanAdminister(UserPrincipal actor, Placement target) {
        if (actor.role() == Role.ROOT) return;
        if (actor.role().isFirmLevel()) {
            if (target.firmId() == null
                    || !target.firmId().equals(actor.realEstateFirmId())) {
                throw new ForbiddenException("This user is not in your firm");
            }
            return;
        }
        throw new ForbiddenException(
                "Only a compliance officer or senior manager may change another user's notifications");
    }

    private void assertCanSeeFirm(UserPrincipal actor, Long firmId) {
        if (actor.role().seesAllFirms()) return;
        if (firmId == null || !firmId.equals(actor.realEstateFirmId())) {
            throw new ForbiddenException("This branch is not in your firm");
        }
    }

    /**
     * A subscription is only meaningful for a branch the user could see deals in — their own for
     * branch-level staff, any branch of their firm for an officer. Without this a toggle could be
     * stored that the recipient query would never honour, which would read as a broken screen.
     */
    private void assertBranchInScope(Placement target, Long branchId) {
        FirmBranch branch = branches.findById(branchId)
                .orElseThrow(() -> new BadRequestException("Branch " + branchId + " not found"));

        if (target.firmWide()) {
            if (!branch.getRealEstateFirmId().equals(target.firmId())) {
                throw new BadRequestException("Branch does not belong to this user's firm");
            }
            return;
        }
        if (!target.branchRoles().containsKey(branchId)) {
            throw new BadRequestException("Branch-level staff can only be notified about their own branches");
        }
    }

    /* ---------- grid assembly ---------- */

    private NotificationPreferenceGridDto grid(Placement user) {
        return grid(user, branchesFor(user));
    }

    /**
     * The branches a user chooses between: every branch they hold a seat in, every active branch of
     * their firm if they are firm-level.
     */
    private List<FirmBranch> branchesFor(Placement user) {
        if (user.firmWide()) {
            return branches.findAllByRealEstateFirmIdOrderByNameAsc(user.firmId())
                    .stream().filter(FirmBranch::isActive).toList();
        }
        return branches.findAllById(user.branchRoles().keySet()).stream()
                .sorted(java.util.Comparator.comparing(FirmBranch::getName))
                .toList();
    }

    /**
     * Builds the full branch x event grid, filling gaps from {@link NotificationDefaults} so the
     * caller always sees an effective answer.
     */
    private NotificationPreferenceGridDto grid(Placement user, List<FirmBranch> scope) {

        Map<String, DealNotificationPreference> stored = new HashMap<>();
        for (DealNotificationPreference p : preferences.findByAppUserId(user.user().getId())) {
            stored.put(key(p.getFirmBranchId(), p.getEventType()), p);
        }

        List<NotificationPreferenceDto> entries = new ArrayList<>();
        for (FirmBranch branch : scope) {
            Role role = user.roleAt(branch.getId());
            if (!NotificationEligibility.isEligible(role)) continue;
            for (DealNotificationEvent event : DealNotificationEvent.values()) {
                DealNotificationPreference p = stored.get(key(branch.getId(), event));
                entries.add(new NotificationPreferenceDto(
                        branch.getId(),
                        branch.getName(),
                        event,
                        p != null ? p.isEnabled()
                                  : NotificationDefaults.defaultEnabled(role, event),
                        p != null ? NotificationPreferenceDto.EXPLICIT
                                  : NotificationPreferenceDto.DEFAULT));
            }
        }
        return new NotificationPreferenceGridDto(user.user().getId(), user.user().getFullName(),
                user.user().getEmail(), user.role(), entries);
    }

    private static String key(Long branchId, DealNotificationEvent event) {
        return branchId + ":" + event.name();
    }

    private UserPrincipal currentPrincipal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal up) return up;
        throw new BadRequestException("No authenticated user");
    }
}
