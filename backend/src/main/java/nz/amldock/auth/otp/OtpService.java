package nz.amldock.auth.otp;

import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.email.EmailChangeNotice;
import nz.amldock.email.EmailLayout;
import nz.amldock.email.EmailMessage;
import nz.amldock.email.EmailService;
import nz.amldock.user.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * Issues and verifies one-time codes. Codes are 6 digits, hashed at rest, single-use, short-lived,
 * and capped by an attempts counter. Delivery goes through the existing {@link EmailService} (real
 * SMTP in prod, Mailpit in dev, logged when mail is off).
 *
 * <p>Failed attempts are counted by {@link OtpAttemptRecorder} rather than here — see that class for
 * why a counter incremented on this side of the call would never be persisted.
 */
@Service
public class OtpService {

    private static final Logger log = LoggerFactory.getLogger(OtpService.class);
    private static final SecureRandom RNG = new SecureRandom();
    private static final List<OtpPurpose> EMAIL_CHANGE_PAIR =
            List.of(OtpPurpose.EMAIL_CHANGE, OtpPurpose.EMAIL_CHANGE_CURRENT);
    private static final String WRONG_PAIR = "One of those codes is wrong or has expired";

    private final OtpCodeRepository codes;
    private final OtpAttemptRecorder attempts;
    private final PasswordEncoder encoder;
    private final EmailService email;
    private final Duration ttl;
    private final int maxAttempts;
    private final int maxIssuesPerWindow;
    private final Duration issueWindow;
    private final int maxFailuresPerWindow;
    private final Duration failureWindow;
    private final int maxIssuesPerAccount;
    private final int maxFailuresPerAccount;

    /**
     * The limits span codes, not just one. A per-code cap alone was reset by asking for a new code,
     * which made the six digits guessable without bound (NV-03).
     *
     * <p>For sign-in the {@code PerWindow} limits count one requester (network) on one account, so
     * a stranger's requests and guesses run out on their own budget and not on the owner's. The
     * {@code PerAccount} limits bound every requester together. They are what stops guessing spread
     * over many networks, and are set well above what one network can reach.
     *
     * <p>An email change has one possible requester, the signed-in user, so only the
     * {@code PerWindow} limits apply there.
     */
    public OtpService(OtpCodeRepository codes,
                      OtpAttemptRecorder attempts,
                      PasswordEncoder encoder,
                      EmailService email,
                      @Value("${OTP_TTL_MINUTES:10}") long ttlMinutes,
                      @Value("${OTP_MAX_ATTEMPTS:5}") int maxAttempts,
                      @Value("${OTP_MAX_ISSUES_PER_WINDOW:5}") int maxIssuesPerWindow,
                      @Value("${OTP_ISSUE_WINDOW_MINUTES:15}") long issueWindowMinutes,
                      @Value("${OTP_MAX_FAILURES_PER_WINDOW:10}") int maxFailuresPerWindow,
                      @Value("${OTP_FAILURE_WINDOW_MINUTES:60}") long failureWindowMinutes,
                      @Value("${OTP_MAX_ISSUES_PER_ACCOUNT:30}") int maxIssuesPerAccount,
                      @Value("${OTP_MAX_FAILURES_PER_ACCOUNT:30}") int maxFailuresPerAccount) {
        this.codes = codes;
        this.attempts = attempts;
        this.encoder = encoder;
        this.email = email;
        this.ttl = Duration.ofMinutes(ttlMinutes);
        this.maxAttempts = maxAttempts;
        this.maxIssuesPerWindow = maxIssuesPerWindow;
        this.issueWindow = Duration.ofMinutes(issueWindowMinutes);
        this.maxFailuresPerWindow = maxFailuresPerWindow;
        this.failureWindow = Duration.ofMinutes(failureWindowMinutes);
        this.maxIssuesPerAccount = maxIssuesPerAccount;
        this.maxFailuresPerAccount = maxFailuresPerAccount;
    }

    /** A random value of the kind {@link #issueSignIn} returns, tied to no code. */
    public static String newChallenge() {
        byte[] buf = new byte[32];
        RNG.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }

    /**
     * Issues a sign-in code, mails it, and returns the challenge that must come back with it.
     *
     * <p>Other live codes are left alone. Cancelling them would let anyone who knows the address
     * kill the code its owner is typing, just by asking for another. Each code has its own attempts
     * and its own challenge, so several at once give a guesser nothing the limits do not count.
     *
     * @param requester the network asking, for the per-requester limits
     */
    @Transactional
    public String issueSignIn(User user, OtpPurpose purpose, String requester) {
        Instant since = Instant.now().minus(issueWindow);
        refuseOver(maxIssuesPerWindow, codes.countByUserIdAndPurposeAndRequesterAndCreatedAtAfter(
                user.getId(), purpose, requester, since), user, purpose, "requester");
        refuseOver(maxIssuesPerAccount, codes.countByUserIdAndPurposeAndCreatedAtAfter(
                user.getId(), purpose, since), user, purpose, "account");

        String challenge = newChallenge();
        OtpCode otp = new OtpCode();
        otp.setChallengeHash(sha256(challenge));
        otp.setRequester(requester);
        saveAndSend(otp, user, purpose, user.getEmail(), code -> renderSignIn(user.getEmail(), code));
        return challenge;
    }

    /**
     * Starts an email change: one code to the address being claimed, one to the address the account
     * has now. {@link #verifyEmailChange} needs both.
     *
     * <p>The new address is stored on its code, so verification can check that the address being
     * claimed is the one the code was actually sent to — see {@link OtpCode#getTargetEmail()}.
     *
     * <p>Asking again cancels the previous pair. {@code consumeOutstanding} is scoped by purpose, so
     * it does not kill a sign-in code the user is halfway through typing.
     */
    @Transactional
    public void issueEmailChange(User user, String newEmail) {
        // Each new pair also kills the one the user is typing and sends two emails, so an unbounded
        // request rate is both a lockout and a mail flood. Both limits before either email.
        Instant since = Instant.now().minus(issueWindow);
        for (OtpPurpose purpose : EMAIL_CHANGE_PAIR) {
            refuseOver(maxIssuesPerWindow, codes.countByUserIdAndPurposeAndCreatedAtAfter(
                    user.getId(), purpose, since), user, purpose, "account");
        }
        for (OtpPurpose purpose : EMAIL_CHANGE_PAIR) {
            codes.consumeOutstanding(user.getId(), purpose, Instant.now());
        }
        saveAndSend(new OtpCode(), user, OtpPurpose.EMAIL_CHANGE, newEmail,
                code -> renderEmailChange(newEmail, code));
        saveAndSend(new OtpCode(), user, OtpPurpose.EMAIL_CHANGE_CURRENT, user.getEmail(),
                code -> renderEmailChangeCurrent(user.getEmail(), code, newEmail));
    }

    private void refuseOver(int max, long recent, User user, OtpPurpose purpose, String counted) {
        if (recent < max) return;
        log.warn("Refused {} OTP for user {}: {} issued to this {} in the last {} min",
                purpose, user.getId(), recent, counted, issueWindow.toMinutes());
        throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,
                "Too many codes requested — try again in a few minutes");
    }

    private void saveAndSend(OtpCode otp, User user, OtpPurpose purpose, String destination,
                             Function<String, EmailMessage> render) {
        String code = String.format("%06d", RNG.nextInt(1_000_000));
        otp.setUserId(user.getId());
        otp.setPurpose(purpose);
        otp.setCodeHash(encoder.encode(code));
        otp.setExpiresAt(Instant.now().plus(ttl));
        // Recorded only when it differs, so the two existing purposes stay exactly as they were.
        if (!destination.equalsIgnoreCase(user.getEmail())) {
            otp.setTargetEmail(destination);
        }
        codes.save(otp);

        // Urgent: someone is waiting at the sign-in screen for this, so it must not queue behind
        // bulk mail for the SES sending rate.
        email.send(render.apply(code).urgent());
        log.info("Issued {} OTP for user {}", purpose, user.getId());
    }

    /**
     * Verifies a sign-in code, consuming it on success.
     *
     * <p>The code is found by its challenge, never by the account alone. A guess without the right
     * challenge finds nothing and writes nothing, so someone who only knows the address cannot spend
     * the owner's attempts or burn their code. Failures count against the network that asked for the
     * code, then against the account as a whole.
     *
     * <p>Deliberately not {@code @Transactional}. Each read runs in its own short transaction and
     * each write in the recorder's, so a guess holds at most one pooled connection at a time. An
     * enclosing transaction here held one connection while the recorder took a second, so ten
     * concurrent wrong guesses took the whole pool and stalled every request in the app (item 14).
     * Callers must not open one around it either.
     */
    public OtpCode verifySignIn(User user, String submittedCode, OtpPurpose purpose, String challenge) {
        if (challenge == null || challenge.isBlank()) {
            throw new BadRequestException("Invalid or expired code");
        }
        OtpCode otp = codes.findByChallengeHashAndUserIdAndPurposeAndConsumedAtIsNull(
                        sha256(challenge), user.getId(), purpose)
                .orElseThrow(() -> new BadRequestException("Invalid or expired code"));
        Instant since = Instant.now().minus(failureWindow);
        reserveGuess(otp, user, purpose,
                () -> codes.sumAttemptsByRequesterSince(user.getId(), purpose, otp.getRequester(), since)
                                >= maxFailuresPerWindow
                        || codes.sumAttemptsSince(user.getId(), purpose, since) >= maxFailuresPerAccount);
        if (!encoder.matches(submittedCode, otp.getCodeHash())) {
            throw new BadRequestException("Invalid or expired code");
        }
        if (!attempts.consume(otp.getId())) {
            // A concurrent request spent it first; a code is good for one sign-in.
            throw new BadRequestException("Invalid or expired code");
        }
        otp.setConsumedAt(Instant.now());
        return otp;
    }

    /**
     * Verifies the pair of codes an email change takes, for a signed-in user. Both are spent if both
     * are right, and neither otherwise, so a slip in one does not mean starting again. A wrong pair
     * costs an attempt on each, and the refusal does not say which was wrong.
     *
     * <p>Returns the new address's code, so the caller can read the address it was bound to.
     *
     * <p>Not {@code @Transactional}, and not to be called inside a transaction, for the reason given
     * on {@link #verifySignIn} (audit finding 15).
     */
    public OtpCode verifyEmailChange(User user, String currentCode, String newCode) {
        OtpCode current = latest(user, OtpPurpose.EMAIL_CHANGE_CURRENT);
        OtpCode claimed = latest(user, OtpPurpose.EMAIL_CHANGE);
        Instant since = Instant.now().minus(failureWindow);
        for (OtpCode otp : List.of(current, claimed)) {
            reserveGuess(otp, user, otp.getPurpose(),
                    () -> codes.sumAttemptsSince(user.getId(), otp.getPurpose(), since) >= maxFailuresPerWindow);
        }
        // Both hashes are always checked, so the time taken doesn't tell which code was wrong.
        boolean both = encoder.matches(currentCode, current.getCodeHash())
                & encoder.matches(newCode, claimed.getCodeHash());
        if (!both || !attempts.consumeBoth(current.getId(), claimed.getId())) {
            throw new BadRequestException(WRONG_PAIR);
        }
        claimed.setConsumedAt(Instant.now());
        return claimed;
    }

    private OtpCode latest(User user, OtpPurpose purpose) {
        return codes.findFirstByUserIdAndPurposeAndConsumedAtIsNullOrderByIdDesc(user.getId(), purpose)
                .orElseThrow(() -> new BadRequestException(WRONG_PAIR));
    }

    /** What every code goes through before the guess is compared with it. */
    private void reserveGuess(OtpCode otp, User user, OtpPurpose purpose, BooleanSupplier failureBudgetSpent) {
        if (otp.isExpired()) {
            throw new BadRequestException(EMAIL_CHANGE_PAIR.contains(purpose) ? WRONG_PAIR : "Invalid or expired code");
        }
        // The failure budget spans every code of this purpose, so a fresh code does not bring a
        // fresh set of guesses.
        if (failureBudgetSpent.getAsBoolean()) {
            attempts.burn(otp.getId());
            log.warn("Refused {} OTP verify for user {}: failure budget for the last {} min is spent",
                    purpose, user.getId(), failureWindow.toMinutes());
            throw new BadRequestException("Too many attempts — try again later");
        }
        // Every write goes through the recorder, in its own transaction, so the throw that reports
        // a failure cannot undo the record of it. The attempt is reserved before the (slow) hash
        // check, so parallel guesses cannot all slip under the cap.
        if (!attempts.reserveAttempt(otp.getId(), maxAttempts)) {
            attempts.burn(otp.getId());
            throw new BadRequestException("Too many attempts — request a new code");
        }
    }

    private static String sha256(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /* ---------- bodies ---------- */

    private EmailMessage renderSignIn(String to, String code) {
        String subject = "Your AMLDOCK sign-in code";
        String text = """
                Your AMLDOCK one-time sign-in code is: %s

                It expires in %d minutes. If you didn't request this, you can ignore this email.

                — AMLDOCK
                """.formatted(code, ttl.toMinutes());
        String body = EmailLayout.paragraph("Use this one-time code to finish signing in:")
                + EmailLayout.code(code)
                + EmailLayout.finePrint("It expires in " + ttl.toMinutes()
                        + " minutes. If you didn't request this, you can ignore this email.");
        String html = EmailLayout.page("Your sign-in code", body);
        return EmailMessage.of(to, subject, html, text);
    }

    /**
     * Deliberately different wording from the sign-in code.
     *
     * <p>This one lands in an inbox that has, most likely, never heard of AMLDOCK, and it says what
     * is being asked for — otherwise a stranger's six-digit code is indistinguishable from phishing.
     * It also tells someone who did not ask for it to do nothing, which is the correct response: an
     * unspent code changes nothing.
     */
    private EmailMessage renderEmailChange(String to, String code) {
        String subject = "Confirm your new AMLDOCK email address";
        String text = """
                Someone asked to use this address for their AMLDOCK account.

                Your confirmation code is: %s

                It expires in %d minutes. If this wasn't you, ignore this email — nothing changes
                until the code is entered.

                — AMLDOCK
                """.formatted(code, ttl.toMinutes());
        String body = EmailLayout.paragraph("Someone asked to use this address for their AMLDOCK account."
                        + " Enter this code to confirm it:")
                + EmailLayout.code(code)
                + EmailLayout.finePrint("It expires in " + ttl.toMinutes() + " minutes. If this wasn't you,"
                        + " ignore this email &mdash; nothing changes until the code is entered.");
        String html = EmailLayout.page("Confirm your email address", body);
        return EmailMessage.of(to, subject, html, text);
    }

    /**
     * To the address the account has now. For its owner this may be the first sign that somebody
     * else is using their session, so it says what the code would do and what to do if it wasn't them.
     */
    private EmailMessage renderEmailChangeCurrent(String to, String code, String newEmail) {
        String masked = EmailChangeNotice.mask(newEmail);
        String subject = "Confirm the change of your AMLDOCK email address";
        String text = """
                A request was made to change your AMLDOCK sign-in email from this address to %s.

                To approve it, enter this code: %s

                It expires in %d minutes. If you didn't ask for this, don't share the code with
                anyone. Your email won't change without it, but someone may be using your account:
                sign out on every device you use and tell your administrator.

                — AMLDOCK
                """.formatted(masked, code, ttl.toMinutes());
        String body = EmailLayout.paragraph("A request was made to change your AMLDOCK sign-in email from this"
                        + " address to " + EmailLayout.escape(masked) + ". Enter this code to approve it:")
                + EmailLayout.code(code)
                + EmailLayout.finePrint("It expires in " + ttl.toMinutes() + " minutes. If you didn't ask for"
                        + " this, don't share the code with anyone. Your email won't change without it, but"
                        + " someone may be using your account: sign out on every device you use and tell your"
                        + " administrator.");
        String html = EmailLayout.page("Approve your email change", body);
        return EmailMessage.of(to, subject, html, text);
    }
}
