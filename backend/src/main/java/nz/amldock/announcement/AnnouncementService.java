package nz.amldock.announcement;

import nz.amldock.announcement.dto.ActiveAnnouncementDto;
import nz.amldock.announcement.dto.AnnouncementDto;
import nz.amldock.audit.AuditAction;
import nz.amldock.audit.AuditService;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.common.exception.NotFoundException;
import nz.amldock.user.User;
import nz.amldock.user.UserPrincipal;
import nz.amldock.user.UserRepository;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Platform Console › Notify. ROOT sends a notice; every active user is queued an email (sent by
 * {@link ScheduledAnnouncementDispatcher}) and sees it as a banner in the app until they close it
 * or it ends.
 */
@Service
public class AnnouncementService {

    static final int MIN_LENGTH = 3;
    static final int MAX_TITLE = 150;
    static final int MAX_MESSAGE = 5000;

    private final AnnouncementRepository announcements;
    private final AnnouncementDeliveryRepository deliveries;
    private final UserRepository users;
    private final NamedParameterJdbcTemplate jdbc;
    private final AuditService audit;

    public AnnouncementService(AnnouncementRepository announcements,
                               AnnouncementDeliveryRepository deliveries, UserRepository users,
                               NamedParameterJdbcTemplate jdbc, AuditService audit) {
        this.announcements = announcements;
        this.deliveries = deliveries;
        this.users = users;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional
    public AnnouncementDto create(String title, String message, Instant bannerUntil) {
        UserPrincipal actor = currentPrincipal();
        String t = title == null ? "" : title.replaceAll("[\\r\\n]+", " ").trim();
        String m = message == null ? "" : message.trim();
        if (t.length() < MIN_LENGTH) throw new BadRequestException("Enter a title");
        if (t.length() > MAX_TITLE) throw new BadRequestException("Keep the title under " + MAX_TITLE + " characters");
        if (m.length() < MIN_LENGTH) throw new BadRequestException("Enter a message");
        if (m.length() > MAX_MESSAGE) throw new BadRequestException("Keep the message under " + MAX_MESSAGE + " characters");
        if (bannerUntil != null && !bannerUntil.isAfter(Instant.now())) {
            throw new BadRequestException("The banner end date must be in the future");
        }

        Announcement a = new Announcement();
        a.setTitle(t);
        a.setMessage(m);
        a.setBannerUntil(bannerUntil);
        a.setCreatedByUserId(actor.id());
        a.setCreatedByName(users.findById(actor.id()).map(User::getFullName).orElse(actor.email()));
        a = announcements.saveAndFlush(a);

        int queued = deliveries.enqueueForActiveUsers(a.getId());
        a.setRecipientCount(queued);

        audit.record(AuditAction.ANNOUNCEMENT_SENT, "Announcement", a.getId(),
                "Notice \"" + t + "\" sent to " + queued + " active user(s)");
        return toDto(a, Map.of(), Instant.now());
    }

    @Transactional(readOnly = true)
    public long audienceCount() {
        return deliveries.countActiveAudience();
    }

    @Transactional(readOnly = true)
    public List<AnnouncementDto> list() {
        Map<Long, Map<String, Long>> counts = new HashMap<>();
        for (AnnouncementDeliveryRepository.StatusCount c : deliveries.countByAnnouncementAndStatus()) {
            counts.computeIfAbsent(c.getAnnouncementId(), k -> new HashMap<>()).put(c.getStatus(), c.getTotal());
        }
        Instant now = Instant.now();
        return announcements.findAllByOrderByCreatedAtDesc().stream()
                .map(a -> toDto(a, counts.getOrDefault(a.getId(), Map.of()), now))
                .toList();
    }

    @Transactional
    public void endBanner(Long id) {
        Announcement a = announcements.findById(id)
                .orElseThrow(() -> new NotFoundException("Notice " + id + " not found"));
        if (a.getBannerEndedAt() != null) return;
        a.setBannerEndedAt(Instant.now());
        audit.record(AuditAction.ANNOUNCEMENT_BANNER_ENDED, "Announcement", a.getId(),
                "Ended the banner for notice \"" + a.getTitle() + "\"");
    }

    @Transactional(readOnly = true)
    public List<ActiveAnnouncementDto> active() {
        return announcements.findLiveFor(currentPrincipal().id(), Instant.now()).stream()
                .map(a -> new ActiveAnnouncementDto(a.getId(), a.getTitle(), a.getMessage(), a.getCreatedAt()))
                .toList();
    }

    /** Closes a banner for the caller. Repeating it, or closing an ended one, is harmless. */
    @Transactional
    public void dismiss(Long id) {
        if (!announcements.existsById(id)) throw new NotFoundException("Notice " + id + " not found");
        jdbc.update("""
                INSERT INTO announcement_dismissal (announcement_id, user_id) VALUES (:a, :u)
                ON CONFLICT DO NOTHING
                """, Map.of("a", id, "u", currentPrincipal().id()));
    }

    private static AnnouncementDto toDto(Announcement a, Map<String, Long> counts, Instant now) {
        String banner = a.getBannerEndedAt() != null ? "ENDED" : a.bannerLive(now) ? "LIVE" : "EXPIRED";
        long pending = counts.getOrDefault("PENDING", 0L) + counts.getOrDefault("IN_PROGRESS", 0L);
        boolean fresh = counts.isEmpty();
        return new AnnouncementDto(a.getId(), a.getTitle(), a.getMessage(), a.getCreatedByName(),
                a.getCreatedAt(), a.getBannerUntil(), a.getBannerEndedAt(), banner,
                a.getRecipientCount(), counts.getOrDefault("SENT", 0L),
                fresh ? a.getRecipientCount() : pending, counts.getOrDefault("FAILED", 0L));
    }

    private static UserPrincipal currentPrincipal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal up) return up;
        throw new BadRequestException("No authenticated user");
    }
}
