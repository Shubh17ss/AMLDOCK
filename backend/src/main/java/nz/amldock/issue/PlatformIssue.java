package nz.amldock.issue;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import nz.amldock.common.audit.BaseEntity;
import nz.amldock.user.Role;

import java.time.Instant;

/**
 * A problem a user reported through "Report issue !". See V76__platform_issue.sql for why the
 * reporter's details are copied onto the row.
 */
@Entity
@Table(name = "platform_issue")
public class PlatformIssue extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "raised_by_user_id")
    private Long raisedByUserId;

    @Column(name = "raised_by_name")
    private String raisedByName;

    @Column(name = "raised_by_email", nullable = false)
    private String raisedByEmail;

    @Enumerated(EnumType.STRING)
    @Column(name = "raised_by_role", nullable = false, length = 32)
    private Role raisedByRole;

    @Column(name = "real_estate_firm_id")
    private Long realEstateFirmId;

    @Column(name = "firm_branch_id")
    private Long firmBranchId;

    @Column(name = "page_path", length = 500)
    private String pagePath;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PlatformIssueStatus status = PlatformIssueStatus.OPEN;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "resolved_by_user_id")
    private Long resolvedByUserId;

    public Long getId() { return id; }
    public Long getRaisedByUserId() { return raisedByUserId; }
    public void setRaisedByUserId(Long v) { this.raisedByUserId = v; }
    public String getRaisedByName() { return raisedByName; }
    public void setRaisedByName(String v) { this.raisedByName = v; }
    public String getRaisedByEmail() { return raisedByEmail; }
    public void setRaisedByEmail(String v) { this.raisedByEmail = v; }
    public Role getRaisedByRole() { return raisedByRole; }
    public void setRaisedByRole(Role v) { this.raisedByRole = v; }
    public Long getRealEstateFirmId() { return realEstateFirmId; }
    public void setRealEstateFirmId(Long v) { this.realEstateFirmId = v; }
    public Long getFirmBranchId() { return firmBranchId; }
    public void setFirmBranchId(Long v) { this.firmBranchId = v; }
    public String getPagePath() { return pagePath; }
    public void setPagePath(String v) { this.pagePath = v; }
    public String getDescription() { return description; }
    public void setDescription(String v) { this.description = v; }
    public PlatformIssueStatus getStatus() { return status; }
    public void setStatus(PlatformIssueStatus v) { this.status = v; }
    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant v) { this.resolvedAt = v; }
    public Long getResolvedByUserId() { return resolvedByUserId; }
    public void setResolvedByUserId(Long v) { this.resolvedByUserId = v; }
}
