package nz.amldock.training;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.ScopeStatusGuard;
import nz.amldock.training.dto.CreateTrainingSessionRequest;
import nz.amldock.training.dto.TrainingAttendeeDto;
import nz.amldock.training.dto.TrainingSessionDto;
import nz.amldock.training.dto.UpdateTrainingSessionRequest;
import nz.amldock.user.Role;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.FirmMembership;
import nz.amldock.user.FirmMembershipRepository;
import nz.amldock.user.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Training sessions and their rosters.
 *
 * The list endpoint is role-aware in the same spirit as
 * {@link nz.amldock.user.UserService#findVisible}: training managers (ROOT, compliance officer,
 * senior manager) see every session in the selected scope, while branch staff see only the
 * sessions they have been assigned to — and only their own attendee row within them.
 *
 * <p>A session with no reporting entity is AMLDOCK training, set by the platform administrator
 * in the platform console: everyone who takes training is enrolled automatically
 * ({@link PlatformTrainingEnrolment}), every entity's register lists it with the roster narrowed
 * to that entity's people, and only the platform administrator may change it. An entity's
 * training managers record attendance on it for their own people.
 */
@Service
public class TrainingSessionService {

    private static final String ENTITY_TYPE = "TrainingSession";

    private final TrainingSessionRepository sessions;
    private final TrainingSessionAttendeeRepository attendees;
    private final TrainingSessionFirmAttendanceRepository firmAttendance;
    private final TrainingProviderRepository providers;
    private final UserRepository users;
    private final FirmMembershipRepository memberships;
    private final FirmBranchRepository branches;
    private final ScopeStatusGuard scope;
    private final AuditService audit;
    private final TrainingNotifier notifier;
    private final PlatformTrainingEnrolment enrolment;

    public TrainingSessionService(TrainingSessionRepository sessions,
                                  TrainingSessionAttendeeRepository attendees,
                                  TrainingSessionFirmAttendanceRepository firmAttendance,
                                  TrainingProviderRepository providers,
                                  UserRepository users,
                                  FirmMembershipRepository memberships,
                                  FirmBranchRepository branches,
                                  ScopeStatusGuard scope,
                                  AuditService audit,
                                  TrainingNotifier notifier,
                                  PlatformTrainingEnrolment enrolment) {
        this.sessions = sessions;
        this.attendees = attendees;
        this.firmAttendance = firmAttendance;
        this.providers = providers;
        this.users = users;
        this.memberships = memberships;
        this.branches = branches;
        this.scope = scope;
        this.audit = audit;
        this.notifier = notifier;
        this.enrolment = enrolment;
    }

    /**
     * Training managers get the scope's whole register; everyone else gets their own assignments.
     *
     * {@code mine} forces the personal view whatever the caller's role, which is what My Training
     * asks for. It deliberately ignores {@code branchId}: firm-level staff are branchless and can
     * be assigned training in several branches at once, so their own list has to span them all.
     */
    @Transactional(readOnly = true)
    public List<TrainingSessionDto> list(Long requestedFirmId, Long branchId, boolean mine) {
        UserPrincipal actor = TrainingScope.currentPrincipal();
        boolean privileged = canViewWholeRegister(actor.role()) && !mine;

        List<TrainingSession> rows;
        Set<Long> platformRoster = null;
        // My Training shows AMLDOCK attendance as the entity they are signed in to recorded it.
        Long attendanceFirm = actor.realEstateFirmId();
        if (privileged) {
            Long firmId = TrainingScope.resolveTargetFirm(actor, requestedFirmId);
            attendanceFirm = firmId;
            // An auditor is held to their session's branch, whatever was asked for.
            Long resolvedBranch = resolveBranch(actor.pinBranch(branchId), firmId);
            rows = sessions.findAllScoped(firmId, resolvedBranch);
            if (firmId != null) {
                // An entity's register also lists AMLDOCK sessions, showing only its own people's
                // rows. With no firm (the platform console) they are the whole list.
                List<TrainingSession> all = new ArrayList<>(rows);
                all.addAll(sessions.findAllScoped(null, null));
                all.sort(REGISTER_ORDER);
                rows = all;
                platformRoster = TrainingScope.membersInScope(memberships, firmId, resolvedBranch);
            }
        } else {
            // Keyed on the caller's own id, so this can only ever return sessions they are on.
            Set<Long> assigned = attendees.findAllByUserId(actor.id()).stream()
                    .map(TrainingSessionAttendee::getTrainingSessionId)
                    .collect(Collectors.toSet());
            rows = assigned.isEmpty() ? List.of() : sessions.findAllByIdInOrdered(assigned);
        }
        return toDtos(rows, actor, privileged, platformRoster, attendanceFirm);
    }

    /** Earliest first, newest first among equals — the repository's own order. */
    private static final Comparator<TrainingSession> REGISTER_ORDER = Comparator
            .comparing(TrainingSession::getSessionDate, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(TrainingSession::getId, Comparator.reverseOrder());

    @Transactional
    public TrainingSessionDto create(CreateTrainingSessionRequest req) {
        UserPrincipal actor = TrainingScope.currentPrincipal();
        Long firmId = TrainingScope.resolveTargetFirm(actor, req.realEstateFirmId());
        Long branchId = resolveBranch(req.firmBranchId(), firmId);
        scope.assertWritable(firmId, branchId);

        TrainingSession s = new TrainingSession();
        s.setName(req.name().trim());
        s.setDescription(trimToNull(req.description()));
        s.setLocation(req.location().trim());
        s.setUrl(TrainingLinks.requireHttpUrlOrNull(req.url()));
        s.setTrainingProviderId(resolveProvider(req.trainingProviderId(), firmId, branchId));
        s.setSessionDate(req.sessionDate());
        s.setTotalMinutes(req.totalMinutes());
        s.setRealEstateFirmId(firmId);
        s.setFirmBranchId(branchId);
        s.setCreatedByUserId(actor.id());
        TrainingSession saved = sessions.save(s);

        List<Long> newlyAssigned;
        if (TrainingScope.isPlatform(firmId)) {
            // AMLDOCK training has no roster to pick: it is everyone's, in every entity, and
            // stays so as people join. Nobody is emailed — it appears in My Training.
            newlyAssigned = enrolment.enrolEveryoneInSession(saved.getId());
        } else {
            // A brand-new session has no existing roster, so everyone added is newly assigned.
            newlyAssigned = replaceRoster(saved, req.assigneeUserIds());
            notifyNewlyAssigned(saved, newlyAssigned);
        }

        audit.record(AuditAction.TRAINING_SESSION_CREATED, ENTITY_TYPE, saved.getId(),
                "Created " + (TrainingScope.isPlatform(firmId) ? "AMLDOCK training session " : "training session ")
                        + saved.getName() + " for " + newlyAssigned.size() + " staff");
        return toDtos(List.of(saved), actor, true, null, null).get(0);
    }

    @Transactional
    public TrainingSessionDto update(Long id, UpdateTrainingSessionRequest req) {
        TrainingSession s = sessions.findById(id)
                .orElseThrow(() -> new NotFoundException("Session " + id + " not found"));
        UserPrincipal actor = TrainingScope.currentPrincipal();
        TrainingScope.assertMayChange(actor, s.getRealEstateFirmId(), "session");
        scope.assertWritable(s.getRealEstateFirmId(), s.getFirmBranchId());

        if (req.name() != null && !req.name().isBlank()) s.setName(req.name().trim());
        // Replace semantics: an empty description means the author cleared it, not "unchanged".
        if (req.description() != null) s.setDescription(trimToNull(req.description()));
        if (req.location() != null && !req.location().isBlank()) s.setLocation(req.location().trim());
        // An empty string clears the link; anything else must be an http(s) URL.
        if (req.url() != null) s.setUrl(TrainingLinks.requireHttpUrlOrNull(req.url()));
        // The date is required on the session, so a null here can only mean "leave it".
        if (req.sessionDate() != null) s.setSessionDate(req.sessionDate());
        if (req.trainingProviderId() != null) {
            s.setTrainingProviderId(resolveProvider(
                    req.trainingProviderId(), s.getRealEstateFirmId(), s.getFirmBranchId()));
        }
        if (req.totalMinutes() != null) s.setTotalMinutes(req.totalMinutes());

        // A supplied roster replaces the old one; omitting it leaves assignments untouched.
        // Only the people this adds get an email — anyone already on the session is left alone.
        // AMLDOCK training has no roster to edit: it is everyone's.
        if (req.assigneeUserIds() != null && !TrainingScope.isPlatform(s.getRealEstateFirmId())) {
            notifyNewlyAssigned(s, replaceRoster(s, req.assigneeUserIds()));
        }

        audit.record(AuditAction.TRAINING_SESSION_UPDATED, ENTITY_TYPE, s.getId(),
                "Updated training session " + s.getName());
        return toDtos(List.of(s), actor, true, null, null).get(0);
    }

    /** Deletes are gated by Role.canDeleteRecords() — and by @PreAuthorize on the controller. */
    @Transactional
    public void delete(Long id) {
        TrainingSession s = sessions.findById(id)
                .orElseThrow(() -> new NotFoundException("Session " + id + " not found"));
        scope.assertWritable(s.getRealEstateFirmId(), s.getFirmBranchId());
        UserPrincipal actor = TrainingScope.currentPrincipal();
        if (!actor.role().canDeleteRecords()) {
            throw new ForbiddenException(
                    "Only ROOT, a senior manager or a compliance officer may delete a session");
        }
        if (actor.role() != Role.ROOT) {
            TrainingScope.assertMayChange(actor, s.getRealEstateFirmId(), "session");
        }
        // Attendee rows cascade in the DB; clear them here so the JPA context agrees.
        attendees.deleteAllByTrainingSessionId(s.getId());
        sessions.delete(s);
        audit.record(AuditAction.TRAINING_SESSION_DELETED, ENTITY_TYPE, id,
                "Deleted training session " + s.getName());
    }

    /**
     * A training manager records whether someone on the roster attended. Idempotent.
     *
     * Attendance is a fact the person running the session observes, so it is theirs to record —
     * staff do not mark their own. Clearing it is allowed because the alternative to fixing a
     * mis-click would be deleting the assignment and losing the rest of the row.
     *
     * Also gated by {@code @PreAuthorize} on the controller; the firm check here is what stops a
     * manager reaching into another firm's session.
     *
     * <p>On an AMLDOCK session — everyone's, in every entity — an entity's training managers record
     * attendance for their own people only, and only in their own entity's record: someone working
     * for two entities has a mark in each. The platform administrator's mark is made in every
     * entity the person works for. Recording who attended is not changing the session, which stays
     * the platform's.
     */
    @Transactional
    public TrainingSessionDto setAttendeeCompletion(Long id, Long userId, boolean completed) {
        TrainingSession s = sessions.findById(id)
                .orElseThrow(() -> new NotFoundException("Session " + id + " not found"));
        UserPrincipal actor = TrainingScope.currentPrincipal();
        if (!isTrainingManager(actor.role())) {
            throw new ForbiddenException("Only training managers may record attendance");
        }
        boolean platform = TrainingScope.isPlatform(s.getRealEstateFirmId());
        if (platform) {
            if (!actor.role().seesAllFirms()
                    && !TrainingScope.holdsActiveSeat(memberships, userId, actor.realEstateFirmId())) {
                throw new ForbiddenException(
                        "You can record attendance on AMLDOCK training only for people in your own reporting entity");
            }
        } else {
            TrainingScope.assertSameFirm(actor, s.getRealEstateFirmId(), "session");
        }
        scope.assertWritable(s.getRealEstateFirmId(), s.getFirmBranchId());

        TrainingSessionAttendee row = attendees
                .findByTrainingSessionIdAndUserId(s.getId(), userId)
                .orElseThrow(() -> new BadRequestException("That user is not assigned to this session"));

        // The entity whose record this writes; null is the platform administrator, for all of them.
        Long attendanceFirm = actor.role().seesAllFirms() ? null : actor.realEstateFirmId();
        boolean changed = platform
                ? setFirmAttendance(row, attendanceFirm, completed)
                : setOwnAttendance(row, completed);
        if (changed && completed) {
            audit.record(AuditAction.TRAINING_SESSION_COMPLETED, ENTITY_TYPE, s.getId(),
                    "Marked user " + userId + " as having attended " + s.getName());
        } else if (changed) {
            audit.record(AuditAction.TRAINING_SESSION_COMPLETION_CLEARED, ENTITY_TYPE, s.getId(),
                    "Cleared attendance for user " + userId + " on " + s.getName());
        }
        // An entity's manager gets back their own people's rows of an AMLDOCK session, as in their
        // register; never the rest of the platform's.
        Set<Long> visible = platform && attendanceFirm != null
                ? TrainingScope.membersInScope(memberships, attendanceFirm, null)
                : null;
        return toDtos(List.of(s), actor, true, visible, attendanceFirm).get(0);
    }

    /** Attendance on an entity's own session, held on the attendee row. Returns whether it changed. */
    private static boolean setOwnAttendance(TrainingSessionAttendee row, boolean completed) {
        if (completed == (row.getCompletedAt() != null)) return false;
        row.setCompletedAt(completed ? Instant.now() : null);
        return true;
    }

    /**
     * Attendance on an AMLDOCK session, held per entity. Returns whether anything changed.
     *
     * @param firmId the entity recording it; null for every entity the person works for
     */
    private boolean setFirmAttendance(TrainingSessionAttendee row, Long firmId, boolean completed) {
        if (!completed) {
            boolean cleared = firmAttendance.clear(row.getId(), firmId) > 0;
            // A mark from before attendance was kept per entity, for someone with no seat anywhere.
            return firmId == null ? setOwnAttendance(row, false) || cleared : cleared;
        }
        Set<Long> firmIds = firmId != null ? Set.of(firmId)
                : memberships.findByUserIdAndActiveTrueOrderByIdAsc(row.getUserId()).stream()
                        .map(FirmMembership::getRealEstateFirmId)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
        if (firmIds.isEmpty()) {
            throw new BadRequestException("That user is not active in any reporting entity");
        }
        Instant now = Instant.now();
        int added = 0;
        for (Long id : firmIds) added += firmAttendance.record(row.getId(), id, now);
        return added > 0;
    }

    /* ---------- helpers ---------- */

    /** May write training records: create and edit sessions and courses, record attendance. */
    static boolean isTrainingManager(Role role) {
        return role == Role.ROOT || role.isComplianceOfficer() || role == Role.SENIOR_MANAGER;
    }

    /**
     * May read the whole register rather than only their own assignments.
     *
     * The managers, plus the auditor — who reads every section and writes nothing (enforced by
     * {@link nz.amldock.auth.AuditReadOnlyFilter}). Kept separate from
     * {@link #isTrainingManager} because conflating the two is what made an auditor's register
     * come back empty: they were falling through to the assignee lookup, and an auditor is never
     * an assignee.
     */
    static boolean canViewWholeRegister(Role role) {
        return isTrainingManager(role) || role.isReadOnly();
    }

    /** The provider must exist in the same firm and branch the session is being filed under. */
    private Long resolveProvider(Long providerId, Long firmId, Long branchId) {
        TrainingProvider p = providers.findById(providerId)
                .orElseThrow(() -> new BadRequestException("Provider " + providerId + " not found"));
        boolean sameFirm = firmId == null
                ? p.getRealEstateFirmId() == null
                : firmId.equals(p.getRealEstateFirmId());
        boolean sameBranch = branchId == null
                ? p.getFirmBranchId() == null
                : branchId.equals(p.getFirmBranchId());
        if (!sameFirm || !sameBranch) {
            throw new BadRequestException("That provider belongs to a different branch");
        }
        return p.getId();
    }

    /**
     * Replace the session's roster, preserving completion for anyone who stays assigned.
     *
     * Every id is checked against the role model rather than trusted: an assignee must be
     * branch-level staff (sales manager, agent, agent PA, branch admin) sitting in this
     * session's branch. Firm-level compliance staff run training and are never assigned to it —
     * and {@code GET /api/users?branchId=} deliberately returns them, so filtering in the UI
     * alone would not be a boundary.
     */
    private List<Long> replaceRoster(TrainingSession session, List<Long> requestedUserIds) {
        Set<Long> wanted = requestedUserIds == null
                ? Set.of()
                : new LinkedHashSet<>(requestedUserIds.stream().filter(java.util.Objects::nonNull).toList());

        TrainingScope.assertAssignable(users, memberships, session.getRealEstateFirmId(),
                session.getFirmBranchId(), wanted);

        List<TrainingSessionAttendee> existing = attendees.findAllByTrainingSessionId(session.getId());
        Set<Long> existingIds = existing.stream()
                .map(TrainingSessionAttendee::getUserId).collect(Collectors.toSet());

        // Drop the people who are no longer on the roster.
        List<TrainingSessionAttendee> removed = existing.stream()
                .filter((a) -> !wanted.contains(a.getUserId())).toList();
        if (!removed.isEmpty()) attendees.deleteAll(removed);

        // Add the newcomers; everyone already there keeps their completedAt.
        List<TrainingSessionAttendee> added = new ArrayList<>();
        for (Long userId : wanted) {
            if (existingIds.contains(userId)) continue;
            TrainingSessionAttendee a = new TrainingSessionAttendee();
            a.setTrainingSessionId(session.getId());
            a.setUserId(userId);
            added.add(a);
        }
        if (!added.isEmpty()) attendees.saveAll(added);

        // The newly-inserted user ids, which is exactly who should be emailed: on create that's
        // everyone, and on edit it's only the people who weren't already on the roster.
        return added.stream().map(TrainingSessionAttendee::getUserId).toList();
    }

    /**
     * Email the people just added to this session — after the transaction commits.
     *
     * The send is @Async, so dispatching inline would let mail escape a rollback and tell staff
     * about a session that no longer exists. The recipients and provider name are resolved here,
     * while the persistence context is still open.
     */
    private void notifyNewlyAssigned(TrainingSession session, List<Long> newUserIds) {
        if (newUserIds.isEmpty()) return;
        List<User> recipients = users.findAllById(newUserIds);
        if (recipients.isEmpty()) return;
        String providerName = session.getTrainingProviderId() == null ? null
                : providers.findById(session.getTrainingProviderId())
                        .map(TrainingProvider::getName).orElse(null);

        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            notifier.notifySessionAssigned(session, providerName, recipients);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                notifier.notifySessionAssigned(session, providerName, recipients);
            }
        });
    }

    /** A branch tag must belong to the target firm; null means firm-wide. */
    private Long resolveBranch(Long branchId, Long firmId) {
        if (branchId == null) return null;
        if (firmId == null) throw new BadRequestException("A branch requires a firm");
        FirmBranch branch = branches.findById(branchId)
                .orElseThrow(() -> new BadRequestException("Branch " + branchId + " not found"));
        if (!firmId.equals(branch.getRealEstateFirmId())) {
            throw new BadRequestException("Branch does not belong to this firm");
        }
        return branch.getId();
    }

    /**
     * Assemble DTOs for a page of sessions with a fixed number of queries — one for every
     * roster, one for the users in them, one for the providers, one for the branches.
     *
     * @param platformRoster on an AMLDOCK session, whose roster is everyone on the platform, the
     *                       people this view may see — an entity's register passes its own people.
     *                       Null shows the whole roster, which only the platform administrator's
     *                       views do.
     * @param attendanceFirm on an AMLDOCK session, the entity whose record of attendance to show.
     *                       Null counts someone as attended if any entity recorded it.
     */
    private List<TrainingSessionDto> toDtos(List<TrainingSession> rows, UserPrincipal actor,
                                            boolean privileged, Set<Long> platformRoster,
                                            Long attendanceFirm) {
        if (rows.isEmpty()) return List.of();

        List<Long> sessionIds = rows.stream().map(TrainingSession::getId).toList();
        Map<Long, List<TrainingSessionAttendee>> rosters = new java.util.HashMap<>(attendees
                .findAllByTrainingSessionIdIn(sessionIds).stream()
                .collect(Collectors.groupingBy(TrainingSessionAttendee::getTrainingSessionId)));
        // An AMLDOCK session's roster is everyone on the platform. An entity's view keeps only its
        // own people, counts included; the personal view keeps only the caller's own row.
        for (TrainingSession s : rows) {
            if (!TrainingScope.isPlatform(s.getRealEstateFirmId())) continue;
            List<TrainingSessionAttendee> all = rosters.getOrDefault(s.getId(), List.of());
            List<TrainingSessionAttendee> kept = !privileged
                    ? all.stream().filter(a -> a.getUserId().equals(actor.id())).toList()
                    : platformRoster == null ? all
                    : all.stream().filter(a -> platformRoster.contains(a.getUserId())).toList();
            rosters.put(s.getId(), kept);
        }

        // When each attendee row was marked attended; absent means not yet.
        Map<Long, Instant> attendedAt = new java.util.HashMap<>();
        rosters.values().forEach((list) -> list.forEach((a) -> {
            if (a.getCompletedAt() != null) attendedAt.put(a.getId(), a.getCompletedAt());
        }));
        List<Long> platformIds = rows.stream()
                .filter((s) -> TrainingScope.isPlatform(s.getRealEstateFirmId()))
                .map(TrainingSession::getId).toList();
        if (!platformIds.isEmpty()) {
            firmAttendance.findAllForSessions(platformIds, attendanceFirm).forEach((f) ->
                    attendedAt.merge(f.getAttendeeId(), f.getCompletedAt(), (x, y) -> x.isBefore(y) ? x : y));
        }

        Set<Long> userIds = new HashSet<>();
        rosters.values().forEach((list) -> list.forEach((a) -> userIds.add(a.getUserId())));
        rows.forEach((s) -> userIds.add(s.getCreatedByUserId()));
        Map<Long, User> userById = userIds.isEmpty() ? Map.of()
                : users.findAllById(userIds).stream().collect(Collectors.toMap(User::getId, Function.identity()));

        Set<Long> providerIds = rows.stream()
                .map(TrainingSession::getTrainingProviderId).filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, TrainingProvider> providerById = providerIds.isEmpty() ? Map.of()
                : providers.findAllById(providerIds).stream()
                        .collect(Collectors.toMap(TrainingProvider::getId, Function.identity()));

        Set<Long> branchIds = rows.stream()
                .map(TrainingSession::getFirmBranchId).filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, FirmBranch> branchById = branchIds.isEmpty() ? Map.of()
                : branches.findAllById(branchIds).stream()
                        .collect(Collectors.toMap(FirmBranch::getId, Function.identity()));

        List<TrainingSessionDto> out = new ArrayList<>(rows.size());
        for (TrainingSession s : rows) {
            List<TrainingSessionAttendee> roster = rosters.getOrDefault(s.getId(), List.of());
            int assigned = roster.size();
            int completed = (int) roster.stream().filter((a) -> attendedAt.containsKey(a.getId())).count();

            Optional<TrainingSessionAttendee> mine = roster.stream()
                    .filter((a) -> a.getUserId().equals(actor.id())).findFirst();

            // Staff see only their own row — the roster is a manager's view.
            List<TrainingSessionAttendee> visible = privileged ? roster : mine.map(List::of).orElse(List.of());
            List<TrainingAttendeeDto> attendeeDtos = visible.stream()
                    .map((a) -> {
                        User u = userById.get(a.getUserId());
                        return TrainingAttendeeDto.attendance(a.getUserId(),
                                u == null ? null : u.getFullName(),
                                u == null ? null : u.getEmail(),
                                u == null ? null : u.getRole(),
                                attendedAt.get(a.getId()));
                    })
                    .sorted(Comparator.comparing(
                            (TrainingAttendeeDto d) -> d.fullName() == null ? "" : d.fullName(),
                            String.CASE_INSENSITIVE_ORDER))
                    .toList();

            TrainingProvider p = providerById.get(s.getTrainingProviderId());
            FirmBranch b = s.getFirmBranchId() == null ? null : branchById.get(s.getFirmBranchId());
            User creator = userById.get(s.getCreatedByUserId());

            out.add(TrainingSessionDto.from(s,
                    p == null ? null : p.getName(),
                    b == null ? null : b.getName(),
                    creator == null ? null : creator.getEmail(),
                    attendeeDtos, assigned, completed,
                    mine.isPresent(), mine.map((a) -> attendedAt.get(a.getId())).orElse(null)));
        }
        return out;
    }

    private static String trimToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }
}
