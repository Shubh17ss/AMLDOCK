package nz.amldock.issue.dto;

import nz.amldock.issue.PlatformIssue;
import nz.amldock.issue.PlatformIssueStatus;
import nz.amldock.user.Role;

import java.time.Instant;

/** One reported issue as Platform Console › Issues shows it, with the entity and branch named. */
public record PlatformIssueDto(
        Long id,
        String raisedByName,
        String raisedByEmail,
        Role raisedByRole,
        Long realEstateFirmId,
        String realEstateFirmName,
        Long firmBranchId,
        String firmBranchName,
        String pagePath,
        String description,
        PlatformIssueStatus status,
        Instant createdAt,
        Instant resolvedAt
) {
    public static PlatformIssueDto from(PlatformIssue i, String firmName, String branchName) {
        return new PlatformIssueDto(i.getId(), i.getRaisedByName(), i.getRaisedByEmail(),
                i.getRaisedByRole(), i.getRealEstateFirmId(), firmName, i.getFirmBranchId(),
                branchName, i.getPagePath(), i.getDescription(), i.getStatus(), i.getCreatedAt(),
                i.getResolvedAt());
    }
}
