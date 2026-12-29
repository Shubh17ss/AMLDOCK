package nz.amldock.deal.access;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.ForbiddenException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.deal.Deal;
import nz.amldock.deal.DealRepository;
import nz.amldock.deal.DealService;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.ScopeStatusGuard;
import nz.amldock.deal.access.dto.DealUserDto;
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
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Who may reach a deal, and letting more people in.
 *
 * <p>Only agents are worth adding. {@code ADMIN} and {@code SALES_MANAGER} already see every deal
 * in their branch and compliance sees every deal in the firm, so a grant to any of them would be a
 * row that changes nothing — offering them would promise access that was already there and imply it
 * could be taken away again by removing the row, which it could not.
 *
 * <p>Reading the list is gated on being able to read the deal. Changing it is narrower: the agent
 * who created it, the branch's admins and sales managers, or firm compliance. An agent added to
 * someone else's deal can work it but cannot go on to add a third — access is something you are
 * given, not something you pass on.
 *
 * <p>A grant works only while its holder is seated in the deal's branch. It is kept when they move
 * away and works again if they come back, so the list says who is currently out of the branch.
 *
 * <p>Not tied to the deal's status: access can be granted and revoked whether the deal is new, in
 * review, on hold, verified or closed. Who can see a deal is not part of what was signed off.
 */
@Service
public class DealUserService {

    /** The roles a grant actually does something for. See the class note. */
    private static final Set<Role> GRANTABLE = Set.of(Role.AGENT, Role.AGENT_PA);

    private final DealUserRepository dealUsers;
    private final DealRepository deals;
    private final UserRepository users;
    private final FirmMembershipRepository memberships;
    private final FirmBranchRepository branches;
    private final DealService dealService;
    private final AuditService audit;
    private final ScopeStatusGuard scope;

    public DealUserService(DealUserRepository dealUsers, DealRepository deals, UserRepository users,
                           FirmMembershipRepository memberships, FirmBranchRepository branches,
                           DealService dealService, AuditService audit, ScopeStatusGuard scope) {
        this.dealUsers = dealUsers;
        this.deals = deals;
        this.users = users;
        this.memberships = memberships;
        this.branches = branches;
        this.dealService = dealService;
        this.audit = audit;
        this.scope = scope;
    }

    /**
     * Everyone who can open this deal by name: the author first, then whoever has been added.
     *
     * <p>Branch managers and firm compliance are not listed. They reach every deal in their scope,
     * so naming them here would turn a short, actionable list into a roster of the office that says
     * nothing specific to this deal.
     */
    @Transactional(readOnly = true)
    public List<DealUserDto> list(Long dealId) {
        Deal deal = mustReadDeal(dealId);

        List<Long> ids = new ArrayList<>();
        ids.add(deal.getCreatedByUserId());
        dealUsers.findAllByDealIdOrderByIdAsc(dealId).forEach(g -> ids.add(g.getUserId()));

        Map<Long, User> byId = new LinkedHashMap<>();
        users.findAllById(ids).forEach(u -> byId.put(u.getId(), u));
        Set<Long> reaching = reachingBranch(deal, ids);

        // Built off `ids` rather than the fetched rows, so the author stays first and the grants
        // keep the order they were made in. A user deleted since is skipped, not rendered blank.
        return ids.stream()
                .distinct()
                .map(byId::get)
                .filter(Objects::nonNull)
                .map(u -> new DealUserDto(u.getId(), u.getFullName(), u.getEmail(), u.getRole(),
                        u.getId().equals(deal.getCreatedByUserId()), reaching.contains(u.getId())))
                .toList();
    }

    /**
     * Who could still be added: the deal's own branch, agents only, minus those already on it.
     *
     * <p>A purpose-built list rather than {@code GET /api/users}, which an agent may not call at
     * all — without this an agent could never share their own deal. It is gated on being able to
     * read the deal and returns only that deal's branch, so it widens nothing else.
     */
    @Transactional(readOnly = true)
    public List<DealUserDto> candidates(Long dealId) {
        Deal deal = mustReadDeal(dealId);
        Set<Long> taken = dealUsers.findAllByDealIdOrderByIdAsc(dealId).stream()
                .map(DealUser::getUserId).collect(Collectors.toSet());
        taken.add(deal.getCreatedByUserId());

        Map<Long, Role> seated = agentsSeatedIn(deal.getFirmBranchId());
        return users.findAllById(seated.keySet()).stream()
                .filter(User::isActive)
                .filter(u -> !taken.contains(u.getId()))
                .sorted(Comparator.comparing(User::getId))
                .map(u -> new DealUserDto(u.getId(), u.getFullName(), u.getEmail(), seated.get(u.getId()), false, true))
                .toList();
    }

    /**
     * Lets agents of the deal's branch onto it. All or nothing: every id is checked first.
     *
     * <p>An id that cannot be added gets one answer whatever the reason — no such account, switched
     * off, another firm's, or a role a grant does nothing for. Anything more would tell the caller
     * about people outside their own branch (audit finding 34).
     */
    @Transactional
    public List<DealUserDto> add(Long dealId, Set<Long> userIds) {
        Deal deal = mustReadDeal(dealId);
        UserPrincipal actor = mustManage(deal);

        Map<Long, User> found = users.findAllById(userIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));

        Map<Long, Role> seated = agentsSeatedIn(deal.getFirmBranchId());

        // Checked per user rather than trusted from the picker: the picker is a convenience, this
        // is the boundary.
        for (Long id : userIds) {
            User u = found.get(id);
            if (u == null || !u.isActive() || !seated.containsKey(id)) {
                throw new BadRequestException("User " + id + " cannot be added to this deal");
            }
        }

        for (Long id : userIds) {
            User u = found.get(id);
            if (id.equals(deal.getCreatedByUserId())) continue;          // already in, by authorship
            if (dealUsers.existsByDealIdAndUserId(dealId, id)) continue; // idempotent

            dealUsers.save(new DealUser(dealId, id, actor.id()));
            audit.record(AuditAction.DEAL_USER_ADDED, "Deal", dealId,
                    "Gave " + u.getFullName() + " access to this deal");
        }
        return list(dealId);
    }

    @Transactional
    public void remove(Long dealId, Long userId) {
        Deal deal = mustReadDeal(dealId);
        mustManage(deal);

        if (userId.equals(deal.getCreatedByUserId())) {
            throw new BadRequestException(
                    "The broker who created this deal cannot be removed from it");
        }
        dealUsers.findByDealIdAndUserId(dealId, userId).ifPresent(grant -> {
            dealUsers.delete(grant);
            String who = users.findById(userId).map(User::getFullName).orElse("User " + userId);
            audit.record(AuditAction.DEAL_USER_REMOVED, "Deal", dealId,
                    "Removed access to this deal for " + who);
        });
    }

    /* ---------- internals ---------- */

    /**
     * The agents with a working seat in this branch, and the role each holds there. Read from the
     * seats, not the account's home branch: an agent may be seated in several.
     */
    private Map<Long, Role> agentsSeatedIn(Long branchId) {
        return memberships.findByFirmBranchIdOrderByUserIdAsc(branchId).stream()
                .filter(FirmMembership::isActive)
                .filter(m -> GRANTABLE.contains(m.getRole()))
                .collect(Collectors.toMap(FirmMembership::getUserId, FirmMembership::getRole));
    }

    /**
     * Which of these accounts still hold a seat that covers the deal's branch: one in it, or a
     * firm-level seat (a deal can be created by an officer).
     */
    private Set<Long> reachingBranch(Deal deal, List<Long> userIds) {
        Long firmId = branches.findById(deal.getFirmBranchId()).map(FirmBranch::getRealEstateFirmId).orElse(null);
        Set<Long> out = new HashSet<>();
        for (FirmMembership m : memberships.findByUserIdIn(userIds)) {
            boolean covers = m.getFirmBranchId() == null
                    ? m.getRealEstateFirmId().equals(firmId)
                    : m.getFirmBranchId().equals(deal.getFirmBranchId());
            if (m.isActive() && covers) out.add(m.getUserId());
        }
        return out;
    }

    /**
     * Loads the deal through {@code DealService.get}, which runs the same read check every other
     * deal-scoped endpoint runs. Going through it rather than repeating the rule is what keeps this
     * tab from drifting out of step with who can actually open the deal.
     */
    private Deal mustReadDeal(Long dealId) {
        dealService.get(dealId);
        return deals.findById(dealId)
                .orElseThrow(() -> new NotFoundException("Deal " + dealId + " not found"));
    }

    /**
     * Who may change the list. Deliberately narrower than who may read it: an agent added to a deal
     * can work it, but cannot hand it on to someone else.
     */
    private UserPrincipal mustManage(Deal deal) {
        UserPrincipal actor = currentPrincipal();
        boolean allowed = switch (actor.role()) {
            case ROOT, AML_COMPLIANCE_OFFICER, AML_SUPPORT_OFFICER, SENIOR_MANAGER -> true;
            case ADMIN, SALES_MANAGER -> deal.getFirmBranchId().equals(actor.firmBranchId());
            case AGENT, AGENT_PA -> actor.id().equals(deal.getCreatedByUserId());
            case AUDIT, FINANCE -> false;
        };
        if (!allowed) {
            throw new ForbiddenException(
                    "Only the agent who created this deal, a branch admin or sales manager of its "
                            + "branch, or a compliance officer or senior manager of the firm may "
                            + "change who can see it");
        }
        scope.assertBranchWritable(deal.getFirmBranchId());
        return actor;
    }

    private UserPrincipal currentPrincipal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal up) return up;
        throw new BadRequestException("No authenticated user");
    }
}
