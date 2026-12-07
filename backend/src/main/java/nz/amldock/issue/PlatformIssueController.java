package nz.amldock.issue;

import jakarta.validation.Valid;
import nz.amldock.issue.dto.PlatformIssueDto;
import nz.amldock.issue.dto.ReportIssueRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * "Report issue !" in the app's top bar, and Platform Console › Issues. Anyone signed in may
 * report one — AUDIT and an inactive entity's users included (both read-only filters exempt the
 * POST); only ROOT lists and resolves them.
 */
@RestController
@RequestMapping("/api/platform-issues")
public class PlatformIssueController {

    private final PlatformIssueService issues;

    public PlatformIssueController(PlatformIssueService issues) {
        this.issues = issues;
    }

    @PostMapping
    @PreAuthorize("isAuthenticated()")
    @ResponseStatus(HttpStatus.CREATED)
    public PlatformIssueDto report(@Valid @RequestBody ReportIssueRequest req) {
        return issues.raise(req.description(), req.pagePath());
    }

    @GetMapping
    @PreAuthorize("hasRole('ROOT')")
    public List<PlatformIssueDto> list() {
        return issues.list();
    }

    @PostMapping("/{id}/resolve")
    @PreAuthorize("hasRole('ROOT')")
    public ResponseEntity<Void> resolve(@PathVariable Long id) {
        issues.resolve(id);
        return ResponseEntity.noContent().build();
    }
}
