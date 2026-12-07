package nz.amldock.announcement;

import jakarta.validation.Valid;
import nz.amldock.announcement.dto.ActiveAnnouncementDto;
import nz.amldock.announcement.dto.AnnouncementDto;
import nz.amldock.announcement.dto.AudienceCountDto;
import nz.amldock.announcement.dto.CreateAnnouncementRequest;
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
 * Platform Console › Notify (ROOT), and the banner every signed-in user sees. Dismissing is open
 * to every role — AUDIT and a deactivated entity's users included (both read-only filters exempt
 * it) — since closing a banner changes nothing but the caller's own view.
 */
@RestController
@RequestMapping("/api/announcements")
public class AnnouncementController {

    private final AnnouncementService announcements;

    public AnnouncementController(AnnouncementService announcements) {
        this.announcements = announcements;
    }

    @PostMapping
    @PreAuthorize("hasRole('ROOT')")
    @ResponseStatus(HttpStatus.CREATED)
    public AnnouncementDto create(@Valid @RequestBody CreateAnnouncementRequest req) {
        return announcements.create(req.title(), req.message(), req.bannerUntil());
    }

    @GetMapping
    @PreAuthorize("hasRole('ROOT')")
    public List<AnnouncementDto> list() {
        return announcements.list();
    }

    @GetMapping("/audience-count")
    @PreAuthorize("hasRole('ROOT')")
    public AudienceCountDto audienceCount() {
        return new AudienceCountDto(announcements.audienceCount());
    }

    @PostMapping("/{id}/end-banner")
    @PreAuthorize("hasRole('ROOT')")
    public ResponseEntity<Void> endBanner(@PathVariable Long id) {
        announcements.endBanner(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/active")
    @PreAuthorize("isAuthenticated()")
    public List<ActiveAnnouncementDto> active() {
        return announcements.active();
    }

    @PostMapping("/{id}/dismiss")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Void> dismiss(@PathVariable Long id) {
        announcements.dismiss(id);
        return ResponseEntity.noContent().build();
    }
}
