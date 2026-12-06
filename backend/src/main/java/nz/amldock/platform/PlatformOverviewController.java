package nz.amldock.platform;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The platform console: AMLDOCK as a whole, not any one reporting entity. ROOT only — it is the
 * one view that spans every entity at once.
 */
@RestController
@RequestMapping("/api/platform")
public class PlatformOverviewController {

    private final PlatformOverviewService overview;

    public PlatformOverviewController(PlatformOverviewService overview) {
        this.overview = overview;
    }

    @GetMapping("/overview")
    @PreAuthorize("hasRole('ROOT')")
    public PlatformOverviewDto overview() {
        return overview.overview();
    }
}
