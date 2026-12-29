package nz.amldock.training;

import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.user.FirmMembership;
import nz.amldock.user.FirmMembershipRepository;
import nz.amldock.user.Role;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The firm/branch scoping rules shared by the two training services. Same semantics as the
 * private helpers in {@link nz.amldock.suspiciousactivity.SuspiciousActivityService}, lifted
 * into one place here because providers and sessions both need them.
 */
final class TrainingScope {

    private TrainingScope() {}

    static UserPrincipal currentPrincipal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal up) return up;
        throw new BadRequestException("No authenticated user");
    }

    /** ROOT may target any firm (or the platform register when null); everyone else is pinned to their own. */
    static Long resolveTargetFirm(UserPrincipal actor, Long requestedFirmId) {
        if (actor.role().seesAllFirms()) return requestedFirmId;
        return actor.realEstateFirmId();
    }

    /** Whether a record is AMLDOCK training: set by the platform, with no reporting entity. */
    static boolean isPlatform(Long recordFirmId) {
        return recordFirmId == null;
    }

    /**
     * The gate for changing a training record — its details, roster, files, or deleting it. A
     * firm's own records answer to {@link #assertSameFirm}; AMLDOCK training is the platform
     * administrator's alone. Firms take it, and cannot edit it.
     */
    static void assertMayChange(UserPrincipal actor, Long recordFirmId, String label) {
        if (isPlatform(recordFirmId) && !actor.role().seesAllFirms()) {
            throw new ForbiddenException("AMLDOCK training can't be changed here — it is set by the platform");
        }
        assertSameFirm(actor, recordFirmId, label);
    }

    /**
     * The firm half of the gate for sitting a course. AMLDOCK courses are taken in every
     * reporting entity, so being assigned (checked by the caller) is the whole test for them.
     */
    static void assertMayTake(UserPrincipal actor, Long recordFirmId, String label) {
        if (isPlatform(recordFirmId)) return;
        assertSameFirm(actor, recordFirmId, label);
    }

    /**
     * Who of AMLDOCK training's everyone-roster a reporting entity's register shows: anyone with a
     * seat (active or not, so a departed person's record stays visible) in {@code firmId} — at
     * {@code branchId} or firm-wide when a branch is in view, the same two tiers the register
     * assigns firm training to. Everyone else's row belongs to another entity and never leaves
     * the server.
     */
    static Set<Long> membersInScope(FirmMembershipRepository memberships, Long firmId, Long branchId) {
        if (firmId == null) return Set.of();
        return memberships.findByRealEstateFirmIdOrderByUserIdAsc(firmId).stream()
                .filter(m -> branchId == null || m.getFirmBranchId() == null
                        || Objects.equals(branchId, m.getFirmBranchId()))
                .map(FirmMembership::getUserId)
                .collect(Collectors.toSet());
    }

    /** Whether {@code userId} holds an active seat in {@code firmId}. */
    static boolean holdsActiveSeat(FirmMembershipRepository memberships, Long userId, Long firmId) {
        if (firmId == null || userId == null) return false;
        return memberships.findByUserIdAndRealEstateFirmIdOrderByIdAsc(userId, firmId).stream()
                .anyMatch(FirmMembership::isActive);
    }

    /** A user may only touch records in their own firm (ROOT: any, including the firm-less one). */
    static void assertSameFirm(UserPrincipal actor, Long recordFirmId, String label) {
        boolean sameFirm = actor.realEstateFirmId() == null
                ? recordFirmId == null
                : actor.realEstateFirmId().equals(recordFirmId);
        if (!sameFirm && !actor.role().seesAllFirms()) {
            throw new ForbiddenException("This " + label + " belongs to another firm");
        }
    }

    /**
     * Who may be assigned training, across two tiers of the same firm:
     *   branch-level staff (sales manager, agent, agent PA, branch admin) sitting in this
     *     record's own branch;
     *   firm-level staff (compliance officer, senior manager), who are branchless and oversee
     *     every branch — they run training and also have their own obligations to meet.
     *
     * ROOT is a platform account with no firm, so it never holds an assignment.
     *
     * Shared by sessions and courses so the rule can't drift between them. Never trust the
     * client's list: {@code GET /api/users?branchId=} returns branch staff *and* the firm's
     * branchless firm-level staff, and neither tier is checked anywhere else.
     */
    static void assertAssignable(UserRepository users, FirmMembershipRepository memberships,
                                 Long firmId, Long branchId, Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) return;

        Map<Long, User> found = users.findAllById(userIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        for (Long userId : userIds) {
            User u = found.get(userId);
            // Judged on their membership in this record's entity, not their account's home: an
            // officer serving two entities can be assigned training in either.
            List<FirmMembership> everHere = firmId == null || u == null ? List.of()
                    : memberships.findByUserIdAndRealEstateFirmIdOrderByIdAsc(userId, firmId);
            // Nothing about an account that was never in this entity, not even whether it exists:
            // ids are sequential, so naming it here would let an officer list every email on the
            // platform. Past this point they are the entity's own people, and may be named.
            if (everHere.isEmpty()) {
                throw new BadRequestException("User " + userId + " is not in this reporting entity");
            }
            // Their seat at this record's branch if they have one, else their firm-level seat, else
            // any seat in the entity (which the branch check below then refuses).
            List<FirmMembership> seats = everHere.stream().filter(FirmMembership::isActive).toList();
            FirmMembership m = seats.stream()
                    .filter(s -> branchId != null && branchId.equals(s.getFirmBranchId())).findFirst()
                    .or(() -> seats.stream().filter(s -> s.getFirmBranchId() == null).findFirst())
                    .or(() -> seats.stream().findFirst())
                    .orElse(null);
            if (m == null) {
                throw new BadRequestException(u.getEmail() + " is no longer active in this reporting entity");
            }
            Role role = m.getRole();
            if (!role.isBranchLevel() && !role.isFirmLevel()) {
                throw new BadRequestException(
                        u.getEmail() + " cannot be assigned training");
            }
            // Only branch staff are pinned to a branch; firm-level staff have none by design.
            if (role.isBranchLevel() && !(branchId != null && branchId.equals(m.getFirmBranchId()))) {
                throw new BadRequestException(u.getEmail() + " is not in this branch");
            }
        }
    }
}
