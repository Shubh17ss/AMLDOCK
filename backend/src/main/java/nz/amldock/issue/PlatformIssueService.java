package nz.amldock.issue;

import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.common.ratelimit.SupportRequestLimit;
import nz.amldock.email.EmailService;
import nz.amldock.email.PlatformIssueEmail;
import nz.amldock.firm.FirmBranch;
import nz.amldock.firm.FirmBranchRepository;
import nz.amldock.firm.RealEstateFirm;
import nz.amldock.firm.RealEstateFirmRepository;
import nz.amldock.issue.dto.PlatformIssueDto;
import nz.amldock.user.Role;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Issues reported by anyone on the platform. Each is saved, every active ROOT user is emailed
 * the details, and the reporter is emailed an acknowledgement. ROOT lists and resolves them in the
 * Platform Console.
 */
@Service
public class PlatformIssueService {

    static final int MIN_DESCRIPTION = 3;
    static final int MAX_DESCRIPTION = 4000;
    static final int MAX_PAGE_PATH = 500;

    private final PlatformIssueRepository issues;
    private final RealEstateFirmRepository firms;
    private final FirmBranchRepository branches;
    private final UserRepository users;
    private final EmailService email;
    private final PlatformIssueEmail issueEmail;
    private final AuditService audit;
    private final SupportRequestLimit limit;

    public PlatformIssueService(PlatformIssueRepository issues, RealEstateFirmRepository firms,
                                FirmBranchRepository branches, UserRepository users,
                                EmailService email, PlatformIssueEmail issueEmail, AuditService audit,
                                SupportRequestLimit limit) {
        this.issues = issues;
        this.firms = firms;
        this.branches = branches;
        this.users = users;
        this.email = email;
        this.issueEmail = issueEmail;
        this.audit = audit;
        this.limit = limit;
    }

    @Transactional
    public PlatformIssueDto raise(String description, String pagePath) {
        UserPrincipal actor = currentPrincipal();
        String text = description == null ? "" : description.trim();
        if (text.length() < MIN_DESCRIPTION) throw new BadRequestException("Describe the issue");
        if (text.length() > MAX_DESCRIPTION) {
            throw new BadRequestException("Keep the description under " + MAX_DESCRIPTION + " characters");
        }
        String page = pagePath == null || pagePath.isBlank() ? null
                : pagePath.trim().substring(0, Math.min(pagePath.trim().length(), MAX_PAGE_PATH));

        // Locked, so parallel reports from one person are counted one after another.
        User reporter = users.findByIdForUpdate(actor.id()).orElse(null);
        limit.check(actor.id(), issues.countByRaisedByUserIdAndCreatedAtAfter(actor.id(), limit.windowStart()));
        RealEstateFirm firm = actor.realEstateFirmId() == null ? null
                : firms.findById(actor.realEstateFirmId()).orElse(null);
        FirmBranch branch = actor.firmBranchId() == null ? null
                : branches.findById(actor.firmBranchId()).orElse(null);

        PlatformIssue i = new PlatformIssue();
        i.setRaisedByUserId(actor.id());
        i.setRaisedByName(reporter == null ? null : reporter.getFullName());
        i.setRaisedByEmail(actor.email());
        i.setRaisedByRole(actor.role());
        i.setRealEstateFirmId(firm == null ? null : firm.getId());
        i.setFirmBranchId(branch == null ? null : branch.getId());
        i.setPagePath(page);
        i.setDescription(text);
        i = issues.save(i);

        audit.record(AuditAction.PLATFORM_ISSUE_RAISED, "PlatformIssue", i.getId(),
                "Issue #" + i.getId() + " reported");

        String firmName = firm == null ? null : firm.getName();
        String branchName = branch == null ? null : branch.getName();
        // Fire-and-forget: EmailService swallows and logs its own failures, so a mail outage
        // never loses the issue the user just reported.
        for (User root : users.findByRoleAndActiveTrue(Role.ROOT)) {
            email.send(issueEmail.renderForAdmin(root.getEmail(), i, firmName, branchName));
        }
        email.send(issueEmail.renderAcknowledgement(i));

        return PlatformIssueDto.from(i, firmName, branchName);
    }

    @Transactional(readOnly = true)
    public List<PlatformIssueDto> list() {
        List<PlatformIssue> rows = issues.findAllByOrderByCreatedAtDesc();
        Map<Long, RealEstateFirm> firmById = firms.findAllById(rows.stream()
                        .map(PlatformIssue::getRealEstateFirmId).filter(Objects::nonNull).distinct().toList())
                .stream().collect(Collectors.toMap(RealEstateFirm::getId, Function.identity()));
        Map<Long, FirmBranch> branchById = branches.findAllById(rows.stream()
                        .map(PlatformIssue::getFirmBranchId).filter(Objects::nonNull).distinct().toList())
                .stream().collect(Collectors.toMap(FirmBranch::getId, Function.identity()));
        return rows.stream().map(i -> {
            RealEstateFirm f = i.getRealEstateFirmId() == null ? null : firmById.get(i.getRealEstateFirmId());
            FirmBranch b = i.getFirmBranchId() == null ? null : branchById.get(i.getFirmBranchId());
            return PlatformIssueDto.from(i, f == null ? null : f.getName(), b == null ? null : b.getName());
        }).toList();
    }

    @Transactional
    public void resolve(Long id) {
        PlatformIssue i = issues.findById(id)
                .orElseThrow(() -> new NotFoundException("Issue " + id + " not found"));
        if (i.getStatus() == PlatformIssueStatus.RESOLVED) return;
        i.setStatus(PlatformIssueStatus.RESOLVED);
        i.setResolvedAt(Instant.now());
        i.setResolvedByUserId(currentPrincipal().id());
        audit.record(AuditAction.PLATFORM_ISSUE_RESOLVED, "PlatformIssue", i.getId(),
                "Resolved issue #" + i.getId() + " from " + i.getRaisedByEmail());
    }

    private static UserPrincipal currentPrincipal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal up) return up;
        throw new BadRequestException("No authenticated user");
    }
}
