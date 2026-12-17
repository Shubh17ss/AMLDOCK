package nz.amldock.user;

import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.firm.DeactivationSource;
import nz.amldock.firm.RealEstateFirm;
import nz.amldock.firm.RealEstateFirmRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Which reporting entities an account belongs to, and in what role. See FirmMembership and
 * V68__firm_membership.sql.
 *
 * <p>A membership is a <em>seat</em>: the firm-level seat (branch null) or one branch's seat. An
 * account holds at most one row per seat (V74), each with its own role.
 *
 * <p>The rules:
 * <ul>
 *   <li>Within one entity an account is either firm-level staff (one firm seat) or holds branch
 *       seats — as many branches as it is added to — never both.</li>
 *   <li>Across entities, an account may be active in several only if every role it holds
 *       {@link Role#mayServeSeveralFirms() may}: firm-level staff and auditors. Anyone else has to
 *       be switched off in one entity before they can be added to another. The old row stays,
 *       inactive, so the deals and the audit trail they left there still name the same person.</li>
 * </ul>
 *
 * <p>Also keeps the account row in step with its memberships ({@link #syncAccount}): app_user's
 * role, firm and branch name the home membership, and its {@code is_active} means "active
 * somewhere". Every method here that changes a membership calls it, so callers need not.
 *
 * <p>Ending sessions is the caller's job (UserService.endSessions), because whether a change calls
 * for it depends on what changed.
 */
@Service
public class MembershipService {

    private final FirmMembershipRepository memberships;
    private final UserRepository users;
    private final RealEstateFirmRepository firms;
    /** Tells the rest of the app an account gained a working seat — see {@link SeatActivated}. */
    private final ApplicationEventPublisher events;

    @Autowired
    public MembershipService(FirmMembershipRepository memberships, UserRepository users,
                             RealEstateFirmRepository firms, ApplicationEventPublisher events) {
        this.memberships = memberships;
        this.users = users;
        this.firms = firms;
        this.events = events;
    }

    /** For unit tests that exercise the membership rule without anyone listening. */
    public MembershipService(FirmMembershipRepository memberships, UserRepository users,
                             RealEstateFirmRepository firms) {
        this(memberships, users, firms, event -> { });
    }

    /* ---------- reads ---------- */

    @Transactional(readOnly = true)
    public List<FirmMembership> activeOf(Long userId) {
        return memberships.findByUserIdAndActiveTrueOrderByIdAsc(userId);
    }

    /** Every row of the account in this entity, oldest first. */
    @Transactional(readOnly = true)
    public List<FirmMembership> in(Long userId, Long firmId) {
        if (firmId == null) return List.of();
        return memberships.findByUserIdAndRealEstateFirmIdOrderByIdAsc(userId, firmId);
    }

    /** The row at exactly this seat: the firm seat when {@code branchId} is null. */
    @Transactional(readOnly = true)
    public Optional<FirmMembership> seat(Long userId, Long firmId, Long branchId) {
        if (firmId == null) return Optional.empty();
        return memberships.findSeat(userId, firmId, branchId);
    }

    /**
     * The account's active row in this entity, preferring the seat at {@code branchId}: what a
     * renewed session in this entity should hold.
     */
    @Transactional(readOnly = true)
    public Optional<FirmMembership> activeIn(Long userId, Long firmId, Long branchId) {
        List<FirmMembership> active = in(userId, firmId).stream().filter(FirmMembership::isActive).toList();
        return active.stream().filter(m -> Objects.equals(m.getFirmBranchId(), branchId)).findFirst()
                .or(() -> active.stream().findFirst());
    }

    /**
     * The branches of {@code firmId} the account is active in as {@code role}: the reach of a
     * branch specialist (FINANCE, AUDIT) across its seats, e.g. for the management report.
     */
    @Transactional(readOnly = true)
    public Set<Long> activeBranches(Long userId, Long firmId, Role role) {
        Set<Long> out = new LinkedHashSet<>();
        for (FirmMembership m : in(userId, firmId)) {
            if (m.isActive() && m.getRole() == role && m.getFirmBranchId() != null) out.add(m.getFirmBranchId());
        }
        return out;
    }

    /**
     * The membership a new session for this account starts in: its home, or failing that its
     * first active one — preferring, either way, an entity that is itself still active, so an
     * officer serving two entities isn't dropped into the read-only one. Empty for ROOT, and
     * for an account active nowhere.
     */
    @Transactional(readOnly = true)
    public Optional<FirmMembership> sessionStart(User u) {
        List<FirmMembership> active = activeOf(u.getId());
        List<FirmMembership> open = active.stream()
                .filter(m -> firms.findById(m.getRealEstateFirmId()).map(RealEstateFirm::isActive).orElse(false))
                .toList();
        return startIn(open, u).or(() -> startIn(active, u));
    }

    private static Optional<FirmMembership> startIn(List<FirmMembership> candidates, User u) {
        return candidates.stream()
                .filter(m -> m.getRealEstateFirmId().equals(u.getRealEstateFirmId()))
                .findFirst()
                .or(() -> candidates.stream().findFirst());
    }

    /* ---------- writes ---------- */

    /** Outcome of {@link #join}: the row, and whether it was there before this call. */
    public record Joined(FirmMembership membership, boolean existed) {}

    /**
     * Puts an account into an entity in a role: a new row, or the old one switched back on with
     * the new role and branch. Refused when the account is active elsewhere in a way the rule does
     * not allow. {@code revealEntity} decides whether that refusal may name the other entity — only
     * a caller who can see every entity should learn where else an address is in use.
     */
    @Transactional
    public Joined join(User u, Role role, Long firmId, Long branchId, boolean revealEntity) {
        users.findByIdForUpdate(u.getId());
        assertAddressFree(u);
        Long seatBranch = role.requiresBranch() ? branchId : null;
        FirmMembership m = memberships.findSeat(u.getId(), firmId, seatBranch).orElse(null);
        boolean existed = m != null;
        if (existed && m.isActive()) {
            throw new ApiException(HttpStatus.CONFLICT, label(u) + (seatBranch == null
                    ? " is already a member of this reporting entity"
                    : " is already a member of this branch"));
        }
        assertMayBeActive(u, firmId, role, existed ? m.getId() : null, revealEntity);
        if (!existed) {
            m = new FirmMembership();
            m.setUserId(u.getId());
            m.setRealEstateFirmId(firmId);
        }
        m.setRole(role);
        m.setFirmBranchId(seatBranch);
        m.setActive(true);
        memberships.save(m);
        syncAccount(u);
        events.publishEvent(new SeatActivated(u.getId()));
        return new Joined(m, existed);
    }

    /** Switches one membership on or off. Switching on is held to the same rule as joining. */
    @Transactional
    public void setActive(User u, FirmMembership m, boolean active, boolean revealEntity) {
        users.findByIdForUpdate(u.getId());
        if (active && !m.isActive()) {
            assertAddressFree(u);
            assertMayBeActive(u, m.getRealEstateFirmId(), m.getRole(), m.getId(), revealEntity);
        }
        m.setActive(active);
        memberships.save(m);
        syncAccount(u);
        if (active) events.publishEvent(new SeatActivated(u.getId()));
    }

    /**
     * A new role and/or branch for one seat, within the same entity. Returns the account's other
     * seats in the entity that the change removed (empty for most changes).
     *
     * <ul>
     *   <li><b>Up to firm level</b> (level 1) from a branch role: the firm seat covers every branch,
     *       and a firm seat and branch seats are never held together in one entity — so every other
     *       seat the account holds here goes, active or not. An auditor seated in three branches
     *       becomes one compliance officer of the entity, not one plus two leftovers.</li>
     *   <li><b>To a branch</b> (down from firm level, or across branches): the seat lands at the
     *       chosen branch. An <em>inactive</em> old seat of theirs already there is removed to make
     *       room; an active one is a conflict, because the account already sits there.</li>
     * </ul>
     *
     * <p>A change of role is held to the same rule as joining: a compliance officer active in two
     * entities cannot become an agent in one of them, because an agent belongs to one entity.
     *
     * <p>Removing a seat touches nothing but the seat. Deals, sign-offs, documents, notes and the
     * audit trail name the account, not the membership, and the seat's refresh tokens cascade with
     * it (V68) — the caller ends the account's sessions anyway.
     */
    @Transactional
    public List<FirmMembership> change(User u, FirmMembership m, Role role, Long branchId, boolean revealEntity) {
        users.findByIdForUpdate(u.getId());
        Long firmId = m.getRealEstateFirmId();
        Long seatBranch = role.requiresBranch() ? branchId : null;

        List<FirmMembership> removing = new ArrayList<>();
        if (role.isFirmLevel() && !m.getRole().isFirmLevel()) {
            in(u.getId(), firmId).stream()
                    .filter(other -> !other.getId().equals(m.getId()))
                    .forEach(removing::add);
        } else if (!Objects.equals(seatBranch, m.getFirmBranchId())) {
            Optional<FirmMembership> there = memberships.findSeat(u.getId(), firmId, seatBranch)
                    .filter(other -> !other.getId().equals(m.getId()));
            if (there.isPresent()) {
                if (there.get().isActive()) {
                    throw new ApiException(HttpStatus.CONFLICT, label(u)
                            + " already has a membership there — change or remove that one instead");
                }
                removing.add(there.get());
            }
        }

        // Judged before anything is removed, and as though the seats going were already gone: they
        // are this change's own doing, not something standing in its way.
        if (m.isActive() && role != m.getRole()) {
            Set<Long> ignoring = new HashSet<>();
            ignoring.add(m.getId());
            removing.forEach(r -> ignoring.add(r.getId()));
            assertMayBeActive(u, firmId, role, ignoring, revealEntity, true);
        }

        if (!removing.isEmpty()) {
            removing.forEach(memberships::delete);
            // Before the seat moves: the old row at the destination must be gone when it lands there.
            memberships.flush();
        }
        m.setRole(role);
        m.setFirmBranchId(seatBranch);
        memberships.save(m);
        syncAccount(u);
        events.publishEvent(new SeatActivated(u.getId()));
        return removing;
    }

    /** Makes {@code m} the account's home: the entity its next sign-in starts in. */
    @Transactional
    public void makeHome(User u, FirmMembership m) {
        copyToAccount(u, m);
    }

    /**
     * Brings app_user in line with the memberships: active iff some membership is, and the home
     * always one of the active ones (refreshed from it, since its role or branch may have moved).
     * With none active the home is left naming the last one, so the row still says where they were.
     */
    @Transactional
    public void syncAccount(User u) {
        if (u.getRole() != null && u.getRole().seesAllFirms()) return;
        List<FirmMembership> active = memberships.findByUserIdAndActiveTrueOrderByIdAsc(u.getId());
        if (active.isEmpty()) {
            u.setActive(false);
            List<FirmMembership> here = in(u.getId(), u.getRealEstateFirmId());
            here.stream().filter(m -> Objects.equals(m.getFirmBranchId(), u.getFirmBranchId())).findFirst()
                    .or(() -> here.stream().findFirst())
                    .ifPresent(m -> copyToAccount(u, m));
            return;
        }
        // Backstop for every path that switches an account on: the partial unique index would
        // refuse it anyway, but as a 500 at flush rather than a clear 409 here.
        assertAddressFree(u);
        u.setActive(true);
        FirmMembership home = active.stream()
                .filter(m -> m.getRealEstateFirmId().equals(u.getRealEstateFirmId())
                        && Objects.equals(m.getFirmBranchId(), u.getFirmBranchId()))
                .findFirst()
                .or(() -> active.stream()
                        .filter(m -> m.getRealEstateFirmId().equals(u.getRealEstateFirmId()))
                        .findFirst())
                .orElse(active.get(0));
        copyToAccount(u, home);
    }

    /**
     * Switches off every active membership in a branch, recording {@code source} as the cause so
     * that switching the branch back on restores exactly these. Returns the accounts touched, whose
     * sessions the caller ends. Only branch-level roles have a branch, so firm-level staff are
     * untouched — they keep read access to the branch through their entity.
     */
    @Transactional
    public List<User> deactivateInBranch(Long branchId, DeactivationSource source) {
        List<User> touched = new ArrayList<>();
        for (FirmMembership m : memberships.findByFirmBranchIdOrderByUserIdAsc(branchId)) {
            if (!m.isActive()) continue;
            User u = users.findByIdForUpdate(m.getUserId())
                    .orElseThrow(() -> new NotFoundException("User " + m.getUserId() + " not found"));
            m.deactivate(source);
            memberships.save(m);
            syncAccount(u);
            touched.add(u);
        }
        return touched;
    }

    /**
     * Switches back on the memberships {@link #deactivateInBranch} switched off for {@code source}.
     * One a manager switched off by hand stays off. So does one whose account has since become
     * active somewhere it can't be active alongside — the branch coming back doesn't unseat them
     * there; it stays marked, and comes back if they are freed and the branch is reactivated again.
     * Returns how many were restored.
     */
    @Transactional
    public int reactivateInBranch(Long branchId, DeactivationSource source) {
        int restored = 0;
        for (FirmMembership m : memberships.findByFirmBranchIdOrderByUserIdAsc(branchId)) {
            if (m.isActive() || m.getDeactivationSource() != source) continue;
            User u = users.findByIdForUpdate(m.getUserId())
                    .orElseThrow(() -> new NotFoundException("User " + m.getUserId() + " not found"));
            if (blockingMembership(u, m.getRealEstateFirmId(), m.getRole(), m.getId()).isPresent()) continue;
            // Someone else is live on this address now (V78): the seat stays off until this
            // account's address is changed, rather than failing the whole restore.
            if (addressTaken(u)) continue;
            m.activate();
            memberships.save(m);
            syncAccount(u);
            events.publishEvent(new SeatActivated(u.getId()));
            restored++;
        }
        return restored;
    }

    /* ---------- one live account per address (V78) ---------- */

    /**
     * Whether {@code u}, currently switched off, could not be switched on because another account
     * is active on the same address. An account that is already active holds the address itself.
     */
    public boolean addressTaken(User u) {
        return !u.isActive() && users.existsActiveByEmailAndIdNot(u.getEmail(), u.getId());
    }

    /** Refuses to switch on an account whose address another active account now holds. */
    public void assertAddressFree(User u) {
        if (!addressTaken(u)) return;
        String holder = users.findActiveByEmail(u.getEmail())
                .map(User::getPublicId).orElse("another user");
        throw new ApiException(HttpStatus.CONFLICT, u.getEmail() + " is in use by active user " + holder
                + ". Change this user's email before reactivating them.");
    }

    /** How a message names an account: the address alone no longer tells two accounts apart. */
    static String label(User u) {
        return u.getPublicId() == null ? u.getEmail() : u.getEmail() + " (ID " + u.getPublicId() + ")";
    }

    /* ---------- the rule ---------- */

    /**
     * The active membership that stops one in {@code firmId} as {@code role}, if any. {@code selfId}
     * is the row being switched on or changed, which never blocks itself.
     */
    private Optional<FirmMembership> blockingMembership(User u, Long firmId, Role role, Long selfId) {
        return blockingMembership(u, firmId, role, selfId == null ? Set.of() : Set.of(selfId));
    }

    /** As above, never blocked by any of the rows in {@code ignoring}. */
    private Optional<FirmMembership> blockingMembership(User u, Long firmId, Role role, Set<Long> ignoring) {
        List<FirmMembership> others = memberships.findByUserIdAndActiveTrueOrderByIdAsc(u.getId())
                .stream()
                .filter(o -> !ignoring.contains(o.getId()))
                .toList();
        // Same entity: firm-level staff hold the one firm seat; branch seats may be many, but the
        // two kinds never mix.
        Optional<FirmMembership> mixed = others.stream()
                .filter(o -> o.getRealEstateFirmId().equals(firmId))
                .filter(o -> o.getRole().isFirmLevel() != role.isFirmLevel())
                .findFirst();
        if (mixed.isPresent()) return mixed;
        // Other entities: allowed only when this role and every role held elsewhere may span them.
        return others.stream()
                .filter(o -> !o.getRealEstateFirmId().equals(firmId))
                .filter(o -> !role.mayServeSeveralFirms() || !o.getRole().mayServeSeveralFirms())
                .findFirst();
    }

    private void assertMayBeActive(User u, Long firmId, Role role, Long selfId, boolean revealEntity) {
        assertMayBeActive(u, firmId, role, selfId == null ? Set.of() : Set.of(selfId), revealEntity, false);
    }

    /**
     * @param roleChange whether this is an existing seat changing role, rather than someone being
     *                   added or switched on — only the wording of the refusal differs
     */
    private void assertMayBeActive(User u, Long firmId, Role role, Set<Long> ignoring,
                                   boolean revealEntity, boolean roleChange) {
        Optional<FirmMembership> found = blockingMembership(u, firmId, role, ignoring);
        if (found.isEmpty()) return;
        FirmMembership blocking = found.get();
        if (blocking.getRealEstateFirmId().equals(firmId)) {
            throw new ApiException(HttpStatus.CONFLICT, label(u) + " is already active here as "
                    + blocking.getRole() + ". A firm-wide role and a branch role can't be held in the"
                    + " same reporting entity — remove that one first.");
        }
        String where = revealEntity
                ? firms.findById(blocking.getRealEstateFirmId()).map(RealEstateFirm::getName)
                        .orElse("another reporting entity")
                : "another reporting entity";
        String why;
        if (role.mayServeSeveralFirms()) {
            why = label(u) + " is active as " + blocking.getRole() + " in " + where
                    + ". Only compliance officers, support officers, senior managers and auditors"
                    + " can belong to more than one reporting entity — deactivate them there first.";
        } else if (roleChange) {
            why = label(u) + " is also active in " + where + ", and " + role
                    + " is a role held in one reporting entity only. Deactivate them there before"
                    + " changing their role here.";
        } else {
            why = label(u) + " is active in " + where + ". Deactivate them there before adding them here.";
        }
        throw new ApiException(HttpStatus.CONFLICT, why);
    }

    private static void copyToAccount(User u, FirmMembership m) {
        if (!Objects.equals(u.getRole(), m.getRole())) u.setRole(m.getRole());
        if (!Objects.equals(u.getRealEstateFirmId(), m.getRealEstateFirmId())) {
            u.setRealEstateFirmId(m.getRealEstateFirmId());
        }
        if (!Objects.equals(u.getFirmBranchId(), m.getFirmBranchId())) u.setFirmBranchId(m.getFirmBranchId());
    }

    /** The membership by id, if it is this account's. Anyone else's reads as missing. */
    @Transactional(readOnly = true)
    public FirmMembership ownedBy(Long userId, Long membershipId) {
        return memberships.findById(membershipId)
                .filter(m -> m.getUserId().equals(userId))
                .orElseThrow(() -> new NotFoundException("Membership " + membershipId + " not found"));
    }
}
