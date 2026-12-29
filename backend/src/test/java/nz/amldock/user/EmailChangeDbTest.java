package nz.amldock.user;

import nz.amldock.auth.otp.OtpPurpose;
import nz.amldock.auth.otp.OtpService;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.email.EmailMessage;
import nz.amldock.email.EmailService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.ActiveProfiles;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Changing your own email against real Postgres (audit findings 15, 16, 17 and 19). Needs the dev
 * Postgres, like the other {@code @SpringBootTest} classes; seeds one account and deletes it.
 *
 * <p>Three connections, and a short wait for one: a guess that held a connection while waiting for
 * another would time out here instead of being refused.
 */
@SpringBootTest(properties = {
        "JWT_SECRET=test-only-secret-test-only-secret-0123456789",
        "spring.datasource.hikari.maximum-pool-size=3",
        "spring.datasource.hikari.minimum-idle=1",
        "spring.datasource.hikari.connection-timeout=3000"})
@ActiveProfiles("dev")
class EmailChangeDbTest {

    @Autowired UserProfileService profile;
    @Autowired OtpService otp;
    @Autowired UserRepository users;
    @MockitoBean EmailService email;

    User user;
    String oldEmail, newEmail;

    @BeforeEach
    void seed() {
        when(email.send(any())).thenReturn(CompletableFuture.completedFuture(true));
        String tag = UUID.randomUUID().toString();
        oldEmail = "email-change-old-" + tag + "@test.invalid";
        newEmail = "email-change-new-" + tag + "@test.invalid";
        User u = new User();
        u.setPublicId(UserPublicIds.newId());
        u.setEmail(oldEmail);
        u.setFullName("Email change test");
        // ROOT: the one role with no firm to set up. Disabled, so nobody can sign in as it.
        u.setRole(Role.ROOT);
        u.setActive(false);
        user = users.saveAndFlush(u);
    }

    @AfterEach
    void tearDown() {
        if (user != null) users.deleteById(user.getId());
    }

    @Test
    void movingTakesBothCodesAndEndsWhatTheOldAddressStarted() {
        String challenge = otp.issueSignIn(user, OtpPurpose.LOGIN, "203.0.113.9");
        String signInCode = codeSentTo(oldEmail);
        profile.requestEmailChange(user.getId(), newEmail);
        String current = codeSentTo(oldEmail);
        String claimed = codeSentTo(newEmail);

        // All a borrowed session has is the code from its own mailbox.
        assertThatThrownBy(() -> profile.verifyEmailChange(user.getId(), other(current), claimed))
                .isInstanceOf(BadRequestException.class);
        assertThat(reload().getEmail()).isEqualTo(oldEmail);

        // One slip does not cost the pair.
        User moved = profile.verifyEmailChange(user.getId(), current, claimed);

        assertThat(moved.getEmail()).isEqualTo(newEmail);
        assertThat(reload().getEmail()).isEqualTo(newEmail);
        assertThat(reload().getTokenVersion()).as("every session ended").isEqualTo(user.getTokenVersion() + 1);
        assertThatThrownBy(() -> otp.verifySignIn(reload(), signInCode, OtpPurpose.LOGIN, challenge))
                .as("a sign-in code sent to the old address is cancelled")
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void manyWrongGuessesAtOnceDoNotStallThePool() throws Exception {
        profile.requestEmailChange(user.getId(), newEmail);
        String current = codeSentTo(oldEmail);
        String claimed = codeSentTo(newEmail);

        ExecutorService threads = Executors.newFixedThreadPool(30);
        List<String> outcomes = new ArrayList<>();
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<String>> running = new ArrayList<>();
            for (int i = 0; i < 30; i++) {
                running.add(threads.submit(() -> {
                    start.await();
                    try {
                        profile.verifyEmailChange(user.getId(), other(current), claimed);
                        return "OK";
                    } catch (RuntimeException ex) {
                        return ex.getClass().getSimpleName();
                    }
                }));
            }
            start.countDown();
            for (Future<String> f : running) outcomes.add(f.get(60, TimeUnit.SECONDS));
        } finally {
            threads.shutdownNow();
        }

        assertThat(outcomes).as("each an ordinary refusal, none a pool timeout").containsOnly("BadRequestException");
        assertThat(reload().getEmail()).isEqualTo(oldEmail);
    }

    /* ---------- helpers ---------- */

    private User reload() {
        return users.findById(user.getId()).orElseThrow();
    }

    private static String other(String code) {
        return code.equals("000000") ? "111111" : "000000";
    }

    /** The last code sent to this address. */
    private String codeSentTo(String address) {
        ArgumentCaptor<EmailMessage> sent = ArgumentCaptor.forClass(EmailMessage.class);
        verify(email, atLeastOnce()).send(sent.capture());
        String body = sent.getAllValues().stream().filter(m -> m.to().equals(address))
                .reduce((a, b) -> b).orElseThrow().textBody();
        Matcher m = Pattern.compile("code(?: is)?: (\\d{6})").matcher(body);
        assertThat(m.find()).as("a code in: " + body).isTrue();
        return m.group(1);
    }
}
