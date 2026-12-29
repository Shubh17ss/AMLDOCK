package nz.amldock.announcement;

import nz.amldock.announcement.dto.AnnouncementDto;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.document.storage.FileStorageService;
import nz.amldock.email.BulkEmailSender;
import nz.amldock.email.EmailService;
import nz.amldock.user.Role;
import nz.amldock.user.UserPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Against the dev database: who a notice is queued for, and who still sees its banner. The
 * dispatcher is switched off so nothing drains the queue mid-test.
 */
@SpringBootTest(properties = {"JWT_SECRET=test-only-secret-test-only-secret-0123456789",
        "amldock.notifications.enabled=false"})
@ActiveProfiles("dev")
class AnnouncementServiceDbTest {

    @Autowired AnnouncementService service;
    @Autowired NamedParameterJdbcTemplate jdbc;
    @MockitoBean FileStorageService storage;
    @MockitoBean EmailService email;
    @MockitoBean BulkEmailSender bulk;

    Long root;
    Long activeUser;
    Long inactiveUser;
    final List<Long> created = new ArrayList<>();

    @BeforeEach
    void seed() {
        root = user("ann-root-", "ROOT", true);
        activeUser = user("ann-active-", "ROOT", true);
        inactiveUser = user("ann-inactive-", "ROOT", false);
        signIn(root, Role.ROOT);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        for (Long id : created) jdbc.update("DELETE FROM announcement WHERE id = :i", Map.of("i", id));
        jdbc.update("DELETE FROM app_user WHERE id IN (:ids)",
                Map.of("ids", List.of(root, activeUser, inactiveUser)));
    }

    private Long user(String prefix, String role, boolean active) {
        return jdbc.queryForObject("""
                INSERT INTO app_user (email, full_name, role, is_active)
                VALUES (:e, 'Ann User', :r, :a) RETURNING id
                """, Map.of("e", prefix + UUID.randomUUID() + "@test.invalid", "r", role, "a", active), Long.class);
    }

    private static void signIn(Long id, Role role) {
        var p = new UserPrincipal(id, "u-" + id + "@test.invalid", null, role, null, null, true);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(p, null, p.getAuthorities()));
    }

    private AnnouncementDto send(String title, Instant until) {
        AnnouncementDto a = service.create(title, "Something to know", until);
        created.add(a.id());
        return a;
    }

    private List<Long> queuedUsers(Long announcementId) {
        return jdbc.queryForList("SELECT recipient_user_id FROM announcement_delivery WHERE announcement_id = :a",
                Map.of("a", announcementId), Long.class);
    }

    @Test
    void queuesEveryActiveUserAndNoInactiveOne() {
        long audience = service.audienceCount();
        AnnouncementDto a = send("Planned maintenance", null);

        List<Long> queued = queuedUsers(a.id());
        assertThat(queued).contains(root, activeUser).doesNotContain(inactiveUser);
        assertThat(a.recipientCount()).isEqualTo(queued.size()).isEqualTo((int) audience);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM announcement_delivery WHERE announcement_id = :a"
                + " AND status <> 'PENDING'", Map.of("a", a.id()), Long.class)).isZero();
        assertThat(service.list()).filteredOn(d -> d.id().equals(a.id())).singleElement()
                .satisfies(d -> {
                    assertThat(d.pending()).isEqualTo(queued.size());
                    assertThat(d.bannerStatus()).isEqualTo("LIVE");
                });
    }

    @Test
    void theBannerShowsUntilDismissedEndedOrExpired() {
        AnnouncementDto kept = send("Known bug", null);
        AnnouncementDto dismissed = send("Dismiss me", null);
        AnnouncementDto ended = send("End me", null);
        AnnouncementDto expiring = send("Short one", Instant.now().plus(1, ChronoUnit.HOURS));
        jdbc.update("UPDATE announcement SET banner_until = now() - interval '1 minute' WHERE id = :i",
                Map.of("i", expiring.id()));
        service.endBanner(ended.id());

        signIn(activeUser, Role.AUDIT);
        service.dismiss(dismissed.id());
        service.dismiss(dismissed.id());   // twice is harmless

        assertThat(service.active()).extracting(a -> a.id())
                .contains(kept.id())
                .doesNotContain(dismissed.id(), ended.id(), expiring.id());

        signIn(root, Role.ROOT);
        assertThat(service.active()).extracting(a -> a.id()).contains(dismissed.id());
        assertThat(service.list()).filteredOn(d -> d.id().equals(expiring.id()))
                .singleElement().extracting(AnnouncementDto::bannerStatus).isEqualTo("EXPIRED");
    }

    @Test
    void deletingARecipientNeverFails() {
        AnnouncementDto a = send("Heads up", null);
        signIn(activeUser, Role.AUDIT);
        service.dismiss(a.id());

        jdbc.update("DELETE FROM app_user WHERE id = :u", Map.of("u", activeUser));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM announcement_delivery WHERE announcement_id = :a"
                + " AND recipient_user_id IS NULL AND recipient_email LIKE 'ann-active-%'", Map.of("a", a.id()), Long.class))
                .isEqualTo(1);
    }

    @Test
    void blankOrPastInputIsRefused() {
        assertThatThrownBy(() -> service.create("  ", "Body", null)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.create("Title", "", null)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.create("Title", "Body", Instant.now().minusSeconds(60)))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.create("x".repeat(151), "Body", null)).isInstanceOf(BadRequestException.class);
    }
}
