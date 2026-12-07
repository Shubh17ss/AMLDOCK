package nz.amldock.issue.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** A reported issue. Who reported it, and from which entity and branch, comes from the session. */
public record ReportIssueRequest(
        @NotBlank(message = "Describe the issue") @Size(max = 4000) String description,
        @Size(max = 500) String pagePath
) {}
