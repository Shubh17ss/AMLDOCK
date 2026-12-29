package nz.amldock.user;

import nz.amldock.auth.RefreshTokenRepository;
import nz.amldock.auth.TokenStateCache;
import nz.amldock.auth.otp.OtpCodeRepository;
import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.BulkValidationException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.common.exception.InactiveAccountExistsException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.common.web.ApiError;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.RealEstateFirm;
import nz.amldock.firm.RealEstateFirmRepository;
import nz.amldock.user.dto.BulkCreateUsersRequest;
import nz.amldock.user.dto.CreateUserRequest;
import nz.amldock.user.dto.EmailMatchDto;
import nz.amldock.user.dto.UpdateUserRequest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class UserService {

    private final UserRepository users;
    private final RealEstateFirmRepository firms;
    private final FirmBranchRepository branches;
    private final PasswordEncoder encoder;
    private final RefreshTokenRepository refreshTokens;
    private final TokenStateCache tokenStates;
    private final OtpCodeRepository otpCodes;
    private final FirmMembershipRepository membershipRepo;
    private final MembershipService memberships;
    /** Says an account is about to go — see {@link AccountDeleting}. */
    private final ApplicationEventPublisher events;

    @org.springframework.beans.factory.annotation.Autowired
    public UserService(UserRepository users,
                       RealEstateFirmRepository firms,
                       FirmBranchRepository branches,
                       PasswordEncoder encoder,
                       RefreshTokenRepository refreshTokens,
                       TokenStateCache tokenStates,
                       OtpCodeRepository otpCodes,
                       FirmMembershipRepository membershipRepo,
                       MembershipService memberships,
                       ApplicationEventPublisher events) {
        this.users = users;
        this.firms = firms;
        this.branches = branches;
        this.encoder = encoder;
        this.refreshTokens = refreshTokens;
        this.tokenStates = tokenStates;
        this.otpCodes = otpCodes;
        this.membershipRepo = membershipRepo;
        this.memberships = memberships;
        this.events = events;
    }

    /** For unit tests that exercise the user rules without anyone listening. */
    public UserService(UserRepository users,
                       RealEstateFirmRepository firms,
                       FirmBranchRepository branches,
                       PasswordEncoder encoder,
                       RefreshTokenRepository refreshTokens,
                       TokenStateCache tokenStates,
                       OtpCodeRepository otpCodes,
                       FirmMembershipRepository membershipRepo,
                       MembershipService memberships) {
        this(users, firms, branches, encoder, refreshTokens, tokenStates, otpCodes, membershipRepo, memberships,
                event -> { });
    }

    /**
     * An account as seen from one seat in a reporting entity: the account, and that membership. The
     * membership is null for ROOT, who belongs to none, and — in an unfiltered platform listing —
     * names the account's home. An account seated in several branches of an entity is listed once
     * per branch.
     *
     * <p>Role, branch and active-ness are the membership's: an officer serving two entities is
     * listed in each with that entity's role, and switched off in one without the other.
     */
    public record Member(User user, FirmMembership membership) {
        public Role role() { return membership == null ? user.getRole() : membership.getRole(); }
        public Long firmId() { return membership == null ? user.getRealEstateFirmId() : membership.getRealEstateFirmId(); }
        public Long branchId() { return membership == null ? user.getFirmBranchId() : membership.getFirmBranchId(); }
        public boolean active() { return membership == null ? user.isActive() : membership.isActive(); }
    }

    /** What {@link #create} did with the address: a new account, or an existing one added here. */
    public record Created(Member member, boolean existingAccount) {}

    // Stable display order so toggling active/inactive (or any update) never reshuffles the list.
    private static final Sort BY_ID = Sort.by(Sort.Direction.ASC, "id");

    @Transactional(readOnly = true)
    public List<User> findAll() {
        return users.findAll(BY_ID);
    }

    /**
     * Users the actor may see, as members of the entity in view, further narrowed to the firm and
     * branch selected in the UI. The tier scope always applies first, so the filter can only ever
     * shrink what the actor is already permitted to see:
     * <ul>
     *   <li>ROOT sees every account. Without a firm, one row per account, in its home entity;
     *       with one, that entity's members plus the firm-less platform accounts (ROOT);</li>
     *   <li>firm-level staff (level 1) see their own entity's members;</li>
     *   <li>nobody else sees the user register — user management is ROOT's and level 1's.</li>
     * </ul>
     * A selected <b>branch</b> keeps that branch's members <em>and</em> the entity's branchless
     * firm-level staff, who oversee the branch without sitting inside it.
     */
    @Transactional(readOnly = true)
    public List<Member> findVisible(UserPrincipal actor, Long firmId, Long branchId) {
        Role role = actor.role();
        List<Member> scoped;
        if (role.seesAllFirms()) {
            scoped = firmId == null ? everyAccount() : membersOf(firmId, true);
        } else if (role.isFirmLevel()) {
            scoped = membersOf(actor.realEstateFirmId(), false);
        } else {
            return List.of();
        }
        return scoped.stream()
                .filter(m -> firmId == null || m.firmId() == null || firmId.equals(m.firmId()))
                .filter(m -> branchId == null || m.branchId() == null || branchId.equals(m.branchId()))
                .toList();
    }

    /** Every account once, at its home seat. ROOT, who has none, as itself. */
    private List<Member> everyAccount() {
        List<User> all = users.findAll(BY_ID);
        Map<Long, List<FirmMembership>> byUser = membershipRepo
                .findByUserIdIn(all.stream().map(User::getId).toList()).stream()
                .collect(Collectors.groupingBy(FirmMembership::getUserId));
        return all.stream().map(u -> {
                    List<FirmMembership> own = byUser.getOrDefault(u.getId(), List.of());
                    return new Member(u, own.stream()
                            .filter(m -> m.getRealEstateFirmId().equals(u.getRealEstateFirmId())
                                    && Objects.equals(m.getFirmBranchId(), u.getFirmBranchId()))
                            .findFirst()
                            .or(() -> own.stream()
                                    .filter(m -> m.getRealEstateFirmId().equals(u.getRealEstateFirmId()))
                                    .findFirst())
                            .orElse(null));
                })
                .toList();
    }

    /** One entity's members, active or not, plus the platform accounts when asked for. */
    private List<Member> membersOf(Long firmId, boolean withPlatformAccounts) {
        List<Member> out = new ArrayList<>(withAccounts(membershipRepo.findByRealEstateFirmIdOrderByUserIdAsc(firmId)));
        if (withPlatformAccounts) {
            users.findAll(BY_ID).stream()
                    .filter(u -> u.getRole().seesAllFirms())
                    .forEach(u -> out.add(new Member(u, null)));
            out.sort(Comparator.comparing(m -> m.user().getId()));
        }
        return out;
    }

    private List<Member> withAccounts(List<FirmMembership> rows) {
        Map<Long, User> byId = users.findAllById(rows.stream().map(FirmMembership::getUserId).toList())
                .stream().collect(Collectors.toMap(User::getId, Function.identity()));
        return rows.stream()
                .filter(m -> byId.containsKey(m.getUserId()))
                .map(m -> new Member(byId.get(m.getUserId()), m))
                .toList();
    }

    @Transactional(readOnly = true)
    public User findById(Long id) {
        return users.findById(id).orElseThrow(() -> new NotFoundException("User " + id + " not found"));
    }

    /**
     * One user, as a member of the entity in view, if the actor could see them in
     * {@link #findVisible}. Same tier rule, so the single-item read never shows more than the list
     * does. Anyone out of scope is a 404, not a 403: ids are sequential, and a different answer
     * would say which ones exist.
     *
     * <p>{@code firmId} picks the entity for ROOT; without it, the account's home.
     * Everyone else always sees the user as a member of their own entity.
     */
    @Transactional(readOnly = true)
    public Member findVisibleById(UserPrincipal actor, Long id, Long firmId) {
        return findVisibleById(actor, id, firmId, null);
    }

    /** As above, at the seat {@code membershipId} names when the user holds several in the entity. */
    @Transactional(readOnly = true)
    public Member findVisibleById(UserPrincipal actor, Long id, Long firmId, Long membershipId) {
        User u = findById(id);
        Role role = actor.role();
        if (role.seesAllFirms()) {
            if (u.getRole().seesAllFirms()) return new Member(u, null);
            Long firm = firmId != null ? firmId : u.getRealEstateFirmId();
            return new Member(u, seatOf(actor, u, firm, membershipId));
        }
        FirmMembership m;
        try {
            m = seatOf(actor, u, actor.realEstateFirmId(), membershipId);
        } catch (NotFoundException | BadRequestException e) {
            throw new NotFoundException("User " + id + " not found");
        }
        if (!role.isFirmLevel()) {
            throw new NotFoundException("User " + id + " not found");
        }
        return new Member(u, m);
    }

    /**
     * The one membership of {@code u} in {@code firmId} a request acts on: the one
     * {@code membershipId} names, else their only one there. A user seated in several branches
     * needs naming, or the request would act on whichever branch happened to come first.
     */
    private FirmMembership seatOf(UserPrincipal actor, User u, Long firmId, Long membershipId) {
        List<FirmMembership> rows = memberships.in(u.getId(), firmId);
        if (membershipId != null) {
            return rows.stream().filter(m -> m.getId().equals(membershipId)).findFirst()
                    .orElseThrow(() -> new NotFoundException("User " + u.getId() + " not found"));
        }
        if (rows.isEmpty()) throw new NotFoundException("User " + u.getId() + " not found");
        if (rows.size() == 1) return rows.get(0);
        throw new BadRequestException(MembershipService.label(u)
                + " belongs to several branches here — say which membership (membershipId)");
    }

    /**
     * Create a user, or add an existing account to this entity. Enforces:
     *   1. the actor may create the requested role (ROOT and level 1, any role but ROOT);
     *   2. firm/branch linkage matches the target role;
     *   3. the new user lands within the actor's own scope (level 1 creates inside its own firm);
     *   4. an address an <em>active</em> account holds joins that account to this entity rather
     *      than failing — if MembershipService's rule allows it: several entities at once for
     *      compliance officers and senior managers only. The account's name is kept; it is theirs,
     *      not this entity's.
     *   5. an address only switched-off accounts hold (V78) is either one of them coming back
     *      ({@code reactivateUserId}) or someone new ({@code asNewUser}) — a leaver's mailbox handed
     *      to their replacement. The creator says which; if they can see such an account and said
     *      neither, the create is refused with {@link InactiveAccountExistsException}. One they
     *      can't see (it was only ever in another entity) is never mentioned: a new account it is.
     */
    @Transactional
    public Created create(UserPrincipal creator, CreateUserRequest req) {
        if (!creator.role().canCreate(req.role())) {
            throw new ForbiddenException(creator.role() + " is not permitted to create " + req.role() + " users");
        }

        Long firmId = req.realEstateFirmId();
        Long branchId = req.firmBranchId();
        bindCreationScope(creator, req.role(), firmId, branchId);
        validateFirmLinkage(req.role(), firmId, branchId);

        User existing = users.findActiveByEmail(req.email()).orElse(null);
        if (existing != null) {
            if (!req.role().requiresFirm() || existing.getRole().seesAllFirms()) {
                throw new BadRequestException("Email already in use");
            }
            MembershipService.Joined joined = memberships.join(
                    existing, req.role(), firmId, branchId, creator.role().seesAllFirms());
            return new Created(new Member(existing, joined.membership()), true);
        }

        if (req.role().requiresFirm()) {
            List<User> earlier = inactiveMatches(creator, req.email(), firmId);
            if (req.reactivateUserId() != null) {
                User back = earlier.stream().filter(e -> e.getId().equals(req.reactivateUserId())).findFirst()
                        .orElseThrow(() -> new BadRequestException(
                                "That user can't be brought back here — onboard them as a new user instead"));
                MembershipService.Joined joined = memberships.join(
                        back, req.role(), firmId, branchId, creator.role().seesAllFirms());
                return new Created(new Member(back, joined.membership()), true);
            }
            if (!earlier.isEmpty() && !req.wantsNewUser()) {
                throw new InactiveAccountExistsException(req.email().toLowerCase()
                        + " belongs to " + (earlier.size() == 1 ? "an inactive user" : "inactive users")
                        + " (" + earlier.stream().map(e -> "ID " + e.getPublicId()).collect(Collectors.joining(", "))
                        + "). Choose whether to reactivate them or onboard a new user.");
            }
        }

        User u = new User();
        u.setPublicId(newPublicId());
        u.setEmail(req.email().toLowerCase());
        u.setFullName(req.fullName());
        // The account's home starts as this membership; see MembershipService.syncAccount.
        u.setRole(req.role());
        u.setRealEstateFirmId(firmId);
        u.setFirmBranchId(branchId);
        // Passwordless: these users sign in with email + OTP.
        u.setActive(true);
        u = users.save(u);
        if (!req.role().requiresFirm()) {
            return new Created(new Member(u, null), false);
        }
        FirmMembership m = memberships.join(u, req.role(), firmId, branchId, true).membership();
        return new Created(new Member(u, m), false);
    }

    /**
     * The switched-off accounts on {@code email} the creator may be told about, newest first: any,
     * for ROOT; otherwise only those that ever held a seat in {@code firmId} (the creator's own
     * entity), so that onboarding never reveals an address was used in another entity. Platform
     * accounts are never candidates — they have no seat to come back to.
     */
    private List<User> inactiveMatches(UserPrincipal creator, String email, Long firmId) {
        List<User> out = new ArrayList<>();
        for (User u : users.findAllByEmail(email)) {
            if (u.isActive() || u.getRole().seesAllFirms()) continue;
            if (!creator.role().seesAllFirms() && memberships.in(u.getId(), firmId).isEmpty()) continue;
            out.add(0, u);
        }
        return out;
    }

    /**
     * What {@link #create} would ask about: the switched-off accounts on this address the creator
     * may bring back into {@code firmId}. Empty when an active account holds it (that one is simply
     * joined) or there is nothing earlier to choose from.
     */
    @Transactional(readOnly = true)
    public List<EmailMatchDto> emailMatches(UserPrincipal creator, String email, Long requestedFirmId) {
        if (creator.role().creatableRoles().isEmpty()) {
            throw new ForbiddenException("You are not permitted to create users");
        }
        Long firmId = creator.role() == Role.ROOT ? requestedFirmId : creator.realEstateFirmId();
        if (firmId == null || users.existsActiveByEmail(email)) return List.of();
        List<EmailMatchDto> out = new ArrayList<>();
        for (User u : inactiveMatches(creator, email, firmId)) {
            List<FirmMembership> seats = creator.role().seesAllFirms()
                    ? membershipRepo.findByUserIdOrderByIdAsc(u.getId())
                    : memberships.in(u.getId(), firmId);
            Instant deactivatedAt = seats.stream().map(FirmMembership::getDeactivatedAt)
                    .filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
            String branchName = u.getFirmBranchId() == null ? null
                    : branches.findById(u.getFirmBranchId()).map(FirmBranch::getName).orElse(null);
            out.add(new EmailMatchDto(u.getId(), u.getPublicId(), u.getFullName(), u.getRole(),
                    u.getFirmBranchId(), branchName, deactivatedAt));
        }
        return out;
    }

    /** A User ID no account has yet. A clash is rare; the unique index is the backstop. */
    private String newPublicId() {
        String id = UserPublicIds.newId();
        while (users.existsByPublicId(id)) id = UserPublicIds.newId();
        return id;
    }

    /** Most users one bulk import may create. Mirrored by MAX_BULK_USERS in userImportExcel.js. */
    public static final int MAX_BULK_ROWS = 50;
    /** RFC 5321 path limit. Checked before the regex so the match always runs on bounded input. */
    private static final int MAX_EMAIL_LENGTH = 254;
    /** users.full_name is VARCHAR(255). */
    private static final int MAX_FULL_NAME_LENGTH = 255;

    // Domain labels exclude '.', so the label and separator never overlap and the match is linear.
    // The previous form ([^@\s]+\.[^@\s]+$ after the '@') backtracked quadratically on a run of dots.
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s.]+(?:\\.[^@\\s.]+)+$");

    /**
     * Bulk-create users from an uploaded spreadsheet. Every row is validated against the same rules as the
     * single-user {@link #create} path (role feasibility, scope binding, firm/branch linkage,
     * existing addresses joining this entity under the membership rule) plus in-file duplicate
     * detection. All-or-nothing: if any row is invalid,
     * a {@link BulkValidationException} listing every reason is thrown and nothing is persisted.
     * Branch-bound rows join {@code req.firmBranchId()}; firm-wide rows join the firm with no branch.
     * Onboarding emails are the caller's to send, once this has committed.
     */
    @Transactional
    public List<Created> createBulk(UserPrincipal creator, BulkCreateUsersRequest req) {
        // Who may import at all is settled before a single row is looked at.
        if (creator.role().creatableRoles().isEmpty()) {
            throw new ForbiddenException("You are not permitted to create users");
        }
        List<BulkCreateUsersRequest.Row> rows = req.rows() == null ? List.of() : req.rows();
        if (rows.isEmpty()) {
            throw new BadRequestException("The file has no rows to import");
        }
        if (rows.size() > MAX_BULK_ROWS) {
            throw new BadRequestException("A bulk import can contain at most " + MAX_BULK_ROWS + " users");
        }

        // Firm context: ROOT supplies it; everyone else is pinned to their own firm.
        Long contextFirmId = creator.role() == Role.ROOT ? req.realEstateFirmId() : creator.realEstateFirmId();

        List<ApiError.FieldError> errors = new ArrayList<>();
        List<Created> created = new ArrayList<>();
        Set<String> seenEmails = new HashSet<>();

        for (int i = 0; i < rows.size(); i++) {
            BulkCreateUsersRequest.Row row = rows.get(i);
            String field = "row " + (i + 1);
            try {
                String fullName = row.fullName() == null ? "" : row.fullName().trim();
                String email = row.email() == null ? "" : row.email().trim();
                if (fullName.isEmpty()) throw new BadRequestException("full name is required");
                if (fullName.length() > MAX_FULL_NAME_LENGTH) throw new BadRequestException("full name is too long");
                if (email.isEmpty()) throw new BadRequestException("email is required");
                if (email.length() > MAX_EMAIL_LENGTH) throw new BadRequestException("email is too long");
                if (!EMAIL.matcher(email).matches()) throw new BadRequestException("invalid email: " + email);

                Role role = parseRole(row.role());
                if (!creator.role().canCreate(role)) {
                    throw new ForbiddenException("you are not permitted to create " + role + " users");
                }

                String emailKey = email.toLowerCase();
                if (!seenEmails.add(emailKey)) {
                    throw new BadRequestException("duplicate email in file: " + email);
                }
                Long firmId = role.requiresFirm() ? contextFirmId : null;
                Long branchId = resolveBranchId(creator, role, req.firmBranchId());

                bindCreationScope(creator, role, firmId, branchId);
                validateFirmLinkage(role, firmId, branchId);

                // The same path as a single create, existing addresses included. Rows are written
                // as they pass; a later row's failure rolls them all back, because the whole
                // import is one transaction and fails by throwing.
                // asNewUser: an import can't stop to ask about each switched-off account on an
                // address, so those rows are new people; bringing someone back is a single add.
                CreateUserRequest single = new CreateUserRequest(email, fullName, role, firmId, branchId,
                        null, true);
                created.add(create(creator, single));
            } catch (ApiException ex) {
                errors.add(new ApiError.FieldError(field, ex.getMessage()));
            }
        }

        if (!errors.isEmpty()) {
            throw new BulkValidationException(errors);
        }
        return created;
    }

    /**
     * Display names the template's dropdown offers that don't normalise to their enum name. Mirrors
     * ROLE_LABELS in the frontend's auth/roles.js; the rest ("Agent PA", "Senior Manager", ...) match
     * once spaces become underscores.
     */
    private static final Map<String, Role> ROLE_LABEL_ALIASES = Map.of(
            "BRANCH_ADMIN", Role.ADMIN,
            "AUDITOR", Role.AUDIT,
            "PLATFORM_ADMINISTRATOR", Role.ROOT);

    /** Normalise a free-text role: case-, space- and hyphen-insensitive against the enum names and display labels. */
    private Role parseRole(String raw) {
        if (raw == null || raw.isBlank()) throw new BadRequestException("role is required");
        String norm = raw.trim().toUpperCase().replaceAll("[\\s-]+", "_");
        for (Role r : Role.values()) {
            if (r.name().equals(norm)) return r;
        }
        Role alias = ROLE_LABEL_ALIASES.get(norm);
        if (alias != null) return alias;
        throw new BadRequestException("unknown role: " + raw.trim());
    }

    /**
     * The branch an imported user joins. Firm-wide roles join no branch; branch-bound rows join the
     * one branch the import was made for. bindCreationScope / validateFirmLinkage then check that
     * the branch is in the firm, active, and the importer's to write to.
     */
    private Long resolveBranchId(UserPrincipal creator, Role role, Long requestedBranchId) {
        if (!role.requiresBranch()) return null;
        if (requestedBranchId == null) {
            throw new BadRequestException("pick a branch for " + role + " users");
        }
        return requestedBranchId;
    }

    /**
     * Edits a user as a member of the entity in view ({@code firmId}: ROOT's pick, or the account's
     * home; everyone else's own entity). Role, branch and active-ness change that membership only.
     * The name and address belong to the account, so for someone who also serves another entity
     * only they themselves or ROOT may change them — one entity's officer must not rename a person
     * out from under another.
     *
     * <p>Nobody changes their own address here. This path asks for no code, so it would let a
     * borrowed session walk around the proof {@link UserProfileService} asks for.
     */
    @Transactional
    public Member update(UserPrincipal actor, Long id, Long firmId, UpdateUserRequest req) {
        return update(actor, id, firmId, null, req);
    }

    @Transactional
    public Member update(UserPrincipal actor, Long id, Long firmId, Long membershipId, UpdateUserRequest req) {
        User u = findById(id);
        boolean isRoot = actor.role() == Role.ROOT;
        Long contextFirm = isRoot
                ? (req.realEstateFirmId() != null ? req.realEstateFirmId()
                        : firmId != null ? firmId : u.getRealEstateFirmId())
                : actor.realEstateFirmId();
        FirmMembership m = u.getRole().seesAllFirms() ? null
                : seatOf(actor, u, contextFirm, membershipId);
        assertCanManage(actor, new Member(u, m));

        if (changes(req.fullName(), u.getFullName()) || changesEmail(req.email(), u.getEmail())) {
            assertMayEditAccount(actor, u, m);
        }
        if (req.fullName() != null && !req.fullName().isBlank()) {
            u.setFullName(req.fullName());
        }
        boolean emailChanged = changesEmail(req.email(), u.getEmail());
        if (emailChanged) {
            if (actor.id().equals(u.getId())) {
                throw new BadRequestException("Change your own email from your Profile page, where it is"
                        + " confirmed with a code");
            }
            // Only a live account claims its address (V78): a switched-off one may share it.
            if (u.isActive() && users.existsActiveByEmailAndIdNot(req.email(), u.getId())) {
                throw new BadRequestException("Email already in use by another active user");
            }
            u.setEmail(req.email().toLowerCase());
        }

        boolean endSeat = false;
        // Role and branch decide what a user *is* in an entity: ROOT's call anywhere, and level 1's
        // within its own entity (assertCanManage has already held them to it). The entity itself
        // is not edited here: a move between entities is "deactivate there, add here", so the old
        // membership keeps its history.
        if (m != null && (req.role() != null || req.firmBranchId() != null)) {
            Role role = req.role() != null ? req.role() : m.getRole();
            // A branch-bound role keeps the seat's branch unless a new one is named; a firm seat
            // has none to keep, so moving one down has to name a branch (validateFirmLinkage asks).
            Long branchId = !role.requiresBranch() ? null
                    : req.firmBranchId() != null ? req.firmBranchId() : m.getFirmBranchId();
            if (role != m.getRole() || !Objects.equals(branchId, m.getFirmBranchId())) {
                changeSeat(actor, u, m, role, branchId);
                endSeat = true;
            }
        } else if (isRoot && m == null && req.role() != null && req.role() != u.getRole()) {
            throw new BadRequestException(
                    "A platform account's role can't be changed here — create the account it should be instead");
        }

        // Suspending switches off this entity's membership only; an officer serving two entities
        // stays live in the other. Who may is assertCanManage, above.
        boolean activeNow = m == null ? u.isActive() : m.isActive();
        if (req.active() != null && req.active() != activeNow) {
            // assertCanManage deliberately lets an actor act on themselves, so that a manager can
            // fix their own name. Suspension is the one thing that must not follow from that: a
            // firm whose only compliance officer switched their own account off has nobody left
            // who can switch it back on.
            if (actor.id().equals(u.getId())) {
                throw new BadRequestException("You can't change your own account's status");
            }
            if (m == null) {
                if (req.active()) memberships.assertAddressFree(u);
                u.setActive(req.active());
            } else {
                if (req.active()) assertScopeActive(m);
                memberships.setActive(u, m, req.active(), isRoot || actor.role().seesAllFirms());
            }
            if (!req.active()) endSeat = true;
        }
        // The address is the credential, so a new one ends every session, wherever it is. A change
        // to a seat ends the sessions in that seat only: one entity must not be able to sign
        // someone out of another (audit finding 18). ROOT has no seat, only the account.
        if (emailChanged || (endSeat && m == null)) {
            endSessions(u);
        } else if (endSeat) {
            endSeatSessions(m);
        }
        return new Member(u, m);
    }

    /**
     * Every seat the account holds in this entity, active or not, oldest first. The controller reads
     * it either side of an update to say in the audit trail which seats a role change folded away.
     */
    @Transactional(readOnly = true)
    public List<FirmMembership> seatsIn(Long userId, Long firmId) {
        return memberships.in(userId, firmId);
    }

    /**
     * Moves one seat to a new role and/or branch.
     *
     * <p>ROOT anywhere, level 1 within its own entity — nobody else changes what a user is. Never
     * your own: a compliance officer who demoted themselves to an agent would leave the firm one
     * officer short with nobody to undo it, and "nobody changes their own standing" is the same
     * line suspension and deletion already draw. ROOT is never a target; it is a platform account,
     * not a seat in an entity.
     */
    private void changeSeat(UserPrincipal actor, User u, FirmMembership m, Role role, Long branchId) {
        if (!actor.role().managesUsers()) {
            throw new ForbiddenException("Only a compliance officer, support officer, senior manager or"
                    + " platform administrator can change a user's role or branch");
        }
        if (actor.id().equals(u.getId())) {
            throw new BadRequestException("You can't change your own role or branch — ask another compliance"
                    + " officer, support officer or senior manager");
        }
        if (!actor.role().canCreate(role)) {
            throw new ForbiddenException("Nobody can be given the " + role + " role here");
        }
        validateFirmLinkage(role, m.getRealEstateFirmId(), branchId);
        // The seats a move up to firm level folds away are gone, and their refresh tokens with them;
        // their access tokens must go at once too.
        memberships.change(u, m, role, branchId, actor.role().seesAllFirms())
                .forEach(removed -> tokenStates.evictSeatAfterCommit(removed.getId()));
    }

    private static boolean changes(String requested, String current) {
        return requested != null && !requested.isBlank() && !requested.equals(current);
    }

    private static boolean changesEmail(String requested, String current) {
        return requested != null && !requested.isBlank() && !requested.equalsIgnoreCase(current);
    }

    private void assertMayEditAccount(UserPrincipal actor, User u, FirmMembership m) {
        if (actor.role() == Role.ROOT || actor.id().equals(u.getId()) || m == null) return;
        boolean elsewhere = membershipRepo.findByUserIdOrderByIdAsc(u.getId()).stream()
                .anyMatch(o -> o.isActive() && !o.getRealEstateFirmId().equals(m.getRealEstateFirmId()));
        if (elsewhere) {
            throw new ForbiddenException("This person also belongs to another reporting entity, so only they or"
                    + " a platform administrator can change their name or email");
        }
    }

    /**
     * Removes a user from the entity in view. Someone who belongs to no other entity loses the
     * account outright, as before; someone who does keeps it, and only this membership goes.
     */
    @Transactional
    public void delete(UserPrincipal actor, Long id, Long firmId) {
        delete(actor, id, firmId, null);
    }

    @Transactional
    public void delete(UserPrincipal actor, Long id, Long firmId, Long membershipId) {
        User u = findById(id);
        if (u.getRole() == Role.ROOT) {
            throw new ForbiddenException("Administrator accounts can't be deleted");
        }
        Long contextFirm = actor.role().seesAllFirms()
                ? (firmId != null ? firmId : u.getRealEstateFirmId())
                : actor.realEstateFirmId();
        FirmMembership m = u.getRole().seesAllFirms() ? null
                : seatOf(actor, u, contextFirm, membershipId);
        assertCanManage(actor, new Member(u, m));
        if (actor.id().equals(u.getId())) {
            throw new BadRequestException("You can't delete your own account");
        }
        boolean elsewhere = m != null && membershipRepo.findByUserIdOrderByIdAsc(u.getId()).stream()
                .anyMatch(o -> !o.getId().equals(m.getId()));
        if (elsewhere) {
            membershipRepo.delete(m);
            membershipRepo.flush();
            memberships.syncAccount(u);
            // The seat's refresh tokens cascaded with it, and with no row to match, its access
            // tokens are refused. The account's other seats keep their sessions.
            tokenStates.evictSeatAfterCommit(m.getId());
            return;
        }
        // Once the row is gone, JwtAuthenticationFilter finds no user and refuses their access
        // tokens; refresh tokens are revoked here so none can be renewed in the meantime (F6).
        refreshTokens.revokeAllForUser(u.getId(), Instant.now());
        tokenStates.evictAfterCommit(u.getId());
        // Lets AMLDOCK training clear the rows it enrolled the account in and nobody touched; any
        // with real progress stay, and refuse the delete below like any other record.
        events.publishEvent(new AccountDeleting(u.getId()));
        try {
            users.delete(u);
            users.flush(); // surface FK violations now rather than at commit
        } catch (DataIntegrityViolationException e) {
            throw new BadRequestException(
                    "This user owns deals or documents and can't be deleted — deactivate them instead");
        }
    }

    /**
     * Who an actor may edit, suspend, delete, or move to another role or branch, judged on the
     * target's membership in the actor's entity:
     *   ROOT     → anyone, except another ROOT account.
     *   level 1  → every member of their own firm, compliance officers, support officers and senior
     *              managers included: the three are equals, and any of them can act on the others.
     *              Their own account too, for a name — but not their own status, role or branch,
     *              which update() and delete() refuse.
     *   everyone else → no one. User management is ROOT's and level 1's alone.
     *
     * <p>Mirrored by canManageMember in frontend/src/auth/roles.js.
     */
    private void assertCanManage(UserPrincipal actor, Member target) {
        User u = target.user();
        if (actor.role() == Role.ROOT) {
            if (u.getRole() == Role.ROOT && !actor.id().equals(u.getId())) {
                throw new ForbiddenException("Another administrator account can't be managed here");
            }
            return;
        }
        if (actor.role().managesUsers()) {
            if (target.firmId() == null || !target.firmId().equals(actor.realEstateFirmId())) {
                throw new ForbiddenException("This user is not in your firm");
            }
            return;
        }
        throw new ForbiddenException("Only a compliance officer, support officer, senior manager or platform"
                + " administrator can manage users");
    }

    /**
     * Password management applies to ROOT only — all other roles are passwordless (email + OTP).
     *
     * <p>For another administrator who has lost theirs, never for yourself: this asks for no current
     * password, so on your own account it would let a borrowed session set one (audit finding 14).
     */
    @Transactional
    public void resetPassword(UserPrincipal actor, Long id, String newPassword) {
        if (actor.id().equals(id)) {
            throw new BadRequestException("Change your own password from your Profile page, with your current one");
        }
        User u = findById(id);
        if (u.getRole() != Role.ROOT) {
            throw new BadRequestException("Only ROOT has a password; other users sign in with email + OTP");
        }
        u.setPasswordHash(encoder.encode(newPassword));
        endSessions(u);
    }

    @Transactional
    public void changeOwnPassword(Long id, String currentPassword, String newPassword) {
        User u = findById(id);
        if (u.getPasswordHash() == null) {
            throw new BadRequestException("This account signs in with email + OTP and has no password");
        }
        if (!encoder.matches(currentPassword, u.getPasswordHash())) {
            throw new BadRequestException("Current password is incorrect");
        }
        u.setPasswordHash(encoder.encode(newPassword));
        endSessions(u);
    }

    /**
     * Ends every session the user holds, on every device, in the same transaction as the change
     * that calls for it (F2, F6):
     * <ul>
     *   <li>bumping the token version kills every access token already issued
     *       (JwtAuthenticationFilter compares it);</li>
     *   <li>revoking the refresh tokens stops any of them being renewed, so a stolen refresh cookie
     *       can't rotate itself into fresh sessions forever;</li>
     *   <li>cancelling the codes already sent stops a sign-in begun under the old address or
     *       password from being finished under the new one.</li>
     * </ul>
     * Called on a password change or reset, an email change, and when a branch or entity closes. A
     * change to one seat calls {@link #endSeatSessions} instead. The controller re-issues a session for the caller afterwards when the change was their own, so
     * they are not signed out by it.
     */
    public void endSessions(User u) {
        u.bumpTokenVersion();
        refreshTokens.revokeAllForUser(u.getId(), Instant.now());
        otpCodes.consumeAllOutstanding(u.getId(), Instant.now());
        tokenStates.evictAfterCommit(u.getId());
    }

    /**
     * Ends the sessions held in one seat, leaving the account's sessions in any other seat alone.
     * Codes are left alone too: cancelling them would let one entity keep a shared member from
     * signing in to another.
     */
    public void endSeatSessions(FirmMembership m) {
        m.bumpTokenVersion();
        refreshTokens.revokeAllForMembership(m.getId(), Instant.now());
        tokenStates.evictSeatAfterCommit(m.getId());
    }

    /**
     * Bind the new user into the creator's scope. ROOT can place users into any firm; level 1 must
     * keep them in its own firm. Nobody else creates users (Role.canCreate has already said so).
     */
    private void bindCreationScope(UserPrincipal creator, Role targetRole, Long firmId, Long branchId) {
        if (creator.role() == Role.ROOT) {
            return; // ROOT assigns firm freely (validateFirmLinkage still checks the firm exists & is active)
        }
        // Creating a firm-level peer, an AUDIT/FINANCE seat or branch staff — either way, inside
        // the creator's own firm. This is the whole difference between them and ROOT.
        if (firmId == null || !firmId.equals(creator.realEstateFirmId())) {
            throw new ForbiddenException("You can only create users within your own firm");
        }
    }

    /**
     * Per-tier linkage rules, driven entirely by Role.requiresFirm()/requiresBranch():
     *   ROOT                                                      → firmId null, branchId null
     *   AML_COMPLIANCE_OFFICER / AML_SUPPORT_OFFICER / SENIOR_MANAGER → firmId required, branchId null
     *   SALES_MANAGER / AGENT / AGENT_PA / ADMIN / AUDIT / FINANCE  → firmId required, branchId required
     */
    private void validateFirmLinkage(Role role, Long firmId, Long branchId) {
        if (!role.requiresFirm()) {
            if (firmId != null) throw new BadRequestException(role + " must not have realEstateFirmId");
            if (branchId != null) throw new BadRequestException(role + " must not have firmBranchId");
            return;
        }
        requireFirm(firmId, role + " requires realEstateFirmId");
        requireActiveFirm(firmId);
        if (role.requiresBranch()) {
            requireBranch(branchId, role + " requires firmBranchId");
            requireBranchInFirm(branchId, firmId);
        } else if (branchId != null) {
            throw new BadRequestException(role + " must not have firmBranchId — they see every branch of their firm");
        }
    }

    private static void requireFirm(Long firmId, String message) {
        if (firmId == null) throw new BadRequestException(message);
    }

    private static void requireBranch(Long branchId, String message) {
        if (branchId == null) throw new BadRequestException(message);
    }

    /**
     * Nobody is switched back on inside a deactivated entity or branch: the branch's reactivation
     * brings its own members back, and a membership switched on ahead of it would let someone in
     * where nothing may change.
     */
    private void assertScopeActive(FirmMembership m) {
        firms.findById(m.getRealEstateFirmId()).filter(f -> !f.isActive()).ifPresent(f -> {
            throw new ApiException(HttpStatus.CONFLICT, f.getName()
                    + " is deactivated — reactivate the reporting entity before its users");
        });
        if (m.getFirmBranchId() == null) return;
        branches.findById(m.getFirmBranchId()).filter(b -> !b.isActive()).ifPresent(b -> {
            throw new ApiException(HttpStatus.CONFLICT, "Branch " + b.getName()
                    + " is deactivated — reactivate the branch before its users");
        });
    }

    private void requireActiveFirm(Long firmId) {
        RealEstateFirm firm = firms.findById(firmId)
                .orElseThrow(() -> new BadRequestException("Real-estate firm " + firmId + " not found"));
        if (!firm.isActive()) {
            throw new BadRequestException("Real-estate firm " + firmId + " is inactive");
        }
    }

    private void requireBranchInFirm(Long branchId, Long firmId) {
        FirmBranch branch = branches.findById(branchId)
                .orElseThrow(() -> new BadRequestException("Branch " + branchId + " not found"));
        if (!branch.getRealEstateFirmId().equals(firmId)) {
            throw new BadRequestException("Branch " + branchId + " does not belong to firm " + firmId);
        }
        if (!branch.isActive()) {
            throw new BadRequestException("Branch " + branchId + " is inactive");
        }
    }
}
