package nz.amldock.auth.otp;

import nz.amldock.common.exception.ApiException;
import nz.amldock.common.exception.BadRequestException;
import nz.amldock.email.EmailMessage;
import nz.amldock.email.EmailService;
import nz.amldock.user.Role;
import nz.amldock.user.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The code lifecycle, and in particular the attempt cap.
 *
 * <p>That cap did not work. {@code verify} was {@code @Transactional} and reports every failure by
 * throwing, so the {@code attempts + 1} it wrote first was rolled back with the exception — the
 * counter never left zero, the limit never fired, and a six-digit code was open to brute force for
 * its whole ten-minute life. The fix moved the bookkeeping to {@link OtpAttemptRecorder}, and the
 * tests here pin the behaviour that proves it: a failure must <em>record</em> something.
 *
 * <p>A real {@code BCryptPasswordEncoder} rather than a mock, because "does the submitted code
 * match the stored hash" is the one thing this class actually decides.
 */
@ExtendWith(MockitoExtension.class)
class OtpServiceTest {

    static final Long USER_ID = 7L;
    static final String CHALLENGE = "the-challenge";
    static final String NETWORK = "203.0.113.9";

    @Mock OtpCodeRepository codes;
    @Mock OtpAttemptRecorder attempts;
    @Mock EmailService email;

    final PasswordEncoder encoder = new BCryptPasswordEncoder(4); // low cost: this runs per assertion

    OtpService service;
    User user;

    @BeforeEach
    void setUp() {
        service = new OtpService(codes, attempts, encoder, email, 10, 5, 5, 15, 10, 60, 30, 30);
        user = new User();
        ReflectionTestUtils.setField(user, "id", USER_ID);
        user.setEmail("agent@firm.nz");
        user.setFullName("An Agent");
        user.setRole(Role.AGENT);
        lenient().when(email.send(any())).thenReturn(CompletableFuture.completedFuture(true));
        lenient().when(codes.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    /** A code stored so that `raw` verifies against it. */
    private OtpCode existing(String raw, int priorAttempts) {
        OtpCode otp = new OtpCode();
        ReflectionTestUtils.setField(otp, "id", 100L);
        otp.setUserId(USER_ID);
        otp.setPurpose(OtpPurpose.LOGIN);
        otp.setCodeHash(encoder.encode(raw));
        otp.setAttempts(priorAttempts);
        otp.setExpiresAt(Instant.now().plusSeconds(600));
        otp.setRequester(NETWORK);
        when(codes.findByChallengeHashAndUserIdAndPurposeAndConsumedAtIsNull(
                sha256(CHALLENGE), USER_ID, OtpPurpose.LOGIN)).thenReturn(Optional.of(otp));
        return otp;
    }

    /* ---------- the cap ---------- */

    /**
     * The attempt is taken from the budget before the hash is checked, in the recorder's own
     * transaction, so the caller's rollback cannot undo it and parallel guesses cannot share it.
     */
    @Test
    void aWrongCodeSpendsAReservedAttempt() {
        OtpCode otp = existing("123456", 0);
        when(attempts.reserveAttempt(otp.getId(), 5)).thenReturn(true);

        assertThatThrownBy(() -> service.verifySignIn(user, "000000", OtpPurpose.LOGIN, CHALLENGE))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Invalid or expired code");

        verify(attempts).reserveAttempt(otp.getId(), 5);
        verify(attempts, never()).consume(any());
        assertThat(otp.getConsumedAt()).as("a wrong guess does not burn the code").isNull();
    }

    @Test
    void aCodeWithNoAttemptLeftIsBurnedAndRefused() {
        OtpCode otp = existing("123456", 5);
        when(attempts.reserveAttempt(otp.getId(), 5)).thenReturn(false);

        assertThatThrownBy(() -> service.verifySignIn(user, "123456", OtpPurpose.LOGIN, CHALLENGE))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Too many attempts");

        verify(attempts).burn(otp.getId());
        // Even the *right* code is refused once the cap is reached — otherwise the limit would only
        // slow an attacker down rather than stop them.
        verify(attempts, never()).consume(any());
    }

    /**
     * NV-03: asking for a new code used to bring five new guesses. The budget spans codes, so a
     * fresh one with zero attempts is still refused once it is spent.
     */
    @Test
    void aFreshCodeIsRefusedOnceItsNetworksFailureBudgetIsSpent() {
        OtpCode otp = existing("123456", 0);
        when(codes.sumAttemptsByRequesterSince(any(), any(), eq(NETWORK), any())).thenReturn(10L);

        assertRefusedAndBurned(otp);
    }

    /** Guessing spread over many networks still runs out, at the account's own, higher, limit. */
    @Test
    void aFreshCodeIsRefusedOnceTheAccountsFailureBudgetIsSpent() {
        OtpCode otp = existing("123456", 0);
        when(codes.sumAttemptsByRequesterSince(any(), any(), any(), any())).thenReturn(0L);
        when(codes.sumAttemptsSince(any(), any(), any())).thenReturn(30L);

        assertRefusedAndBurned(otp);
    }

    /** Ten failures from elsewhere used to lock the owner out. They are another network's. */
    @Test
    void anotherNetworksFailuresDoNotBlockTheOwner() {
        OtpCode otp = existing("123456", 0);
        when(codes.sumAttemptsByRequesterSince(any(), any(), eq(NETWORK), any())).thenReturn(0L);
        when(codes.sumAttemptsSince(any(), any(), any())).thenReturn(10L);
        when(attempts.reserveAttempt(otp.getId(), 5)).thenReturn(true);
        when(attempts.consume(otp.getId())).thenReturn(true);

        assertThat(service.verifySignIn(user, "123456", OtpPurpose.LOGIN, CHALLENGE)).isSameAs(otp);
    }

    private void assertRefusedAndBurned(OtpCode otp) {
        assertThatThrownBy(() -> service.verifySignIn(user, "123456", OtpPurpose.LOGIN, CHALLENGE))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Too many attempts");

        verify(attempts).burn(otp.getId());
        verify(attempts, never()).reserveAttempt(any(), org.mockito.ArgumentMatchers.anyInt());
    }

    /* ---------- the challenge ---------- */

    /**
     * The lockout: anyone who knew the address could spend the owner's attempts. Without the
     * challenge a guess finds no code, so there is nothing for it to count against.
     */
    @Test
    void aGuessWithoutTheChallengeTouchesNothing() {
        for (String challenge : new String[]{null, "", "a-made-up-one"}) {
            assertThatThrownBy(() -> service.verifySignIn(user, "123456", OtpPurpose.LOGIN, challenge))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessage("Invalid or expired code");
        }
        verifyNoInteractions(attempts);
    }

    @Test
    void aSignInCodeStoresOnlyTheHashOfItsChallenge() {
        String challenge = service.issueSignIn(user, OtpPurpose.LOGIN, NETWORK);

        ArgumentCaptor<OtpCode> saved = ArgumentCaptor.forClass(OtpCode.class);
        verify(codes).save(saved.capture());
        assertThat(saved.getValue().getChallengeHash()).isEqualTo(sha256(challenge));
        assertThat(saved.getValue().getRequester()).isEqualTo(NETWORK);
    }

    /** Asking for a code used to kill the one the owner was typing. */
    @Test
    void askingForASignInCodeCancelsNoOther() {
        service.issueSignIn(user, OtpPurpose.LOGIN, NETWORK);

        verify(codes, never()).consumeOutstanding(any(), any(), any());
    }

    private static String sha256(String s) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /* ---------- the happy path ---------- */

    @Test
    void theRightCodeIsAcceptedAndConsumed() {
        OtpCode otp = existing("123456", 0);
        when(attempts.reserveAttempt(otp.getId(), 5)).thenReturn(true);
        when(attempts.consume(otp.getId())).thenReturn(true);

        OtpCode consumed = service.verifySignIn(user, "123456", OtpPurpose.LOGIN, CHALLENGE);

        assertThat(consumed.getConsumedAt()).isNotNull();
        verify(attempts).consume(otp.getId());
        assertThat(otp.getConsumedAt()).as("single use — the row is spent").isNotNull();
    }

    /** Two requests with the right code at once: only the one that spends the row signs in. */
    @Test
    void theRightCodeLosesToAConcurrentUse() {
        OtpCode otp = existing("123456", 0);
        when(attempts.reserveAttempt(otp.getId(), 5)).thenReturn(true);
        when(attempts.consume(otp.getId())).thenReturn(false);

        assertThatThrownBy(() -> service.verifySignIn(user, "123456", OtpPurpose.LOGIN, CHALLENGE))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Invalid or expired code");
    }

    @Test
    void anExpiredCodeIsRefusedWithoutCountingAnAttempt() {
        OtpCode otp = existing("123456", 0);
        otp.setExpiresAt(Instant.now().minusSeconds(1));

        assertThatThrownBy(() -> service.verifySignIn(user, "123456", OtpPurpose.LOGIN, CHALLENGE))
                .isInstanceOf(BadRequestException.class);

        // Nothing to count: an expired code cannot be guessed into working, so an attempt against
        // it says nothing about anybody's intent.
        verify(attempts, never()).reserveAttempt(any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void aMissingCodeReadsTheSameAsAWrongOne() {
        when(codes.findByChallengeHashAndUserIdAndPurposeAndConsumedAtIsNull(any(), any(), any()))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.verifySignIn(user, "123456", OtpPurpose.LOGIN, CHALLENGE))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Invalid or expired code");
    }

    /* ---------- issuing ---------- */

    @Test
    void aSignInCodeGoesToTheUsersOwnAddressAndCarriesNoTarget() {
        service.issueSignIn(user, OtpPurpose.LOGIN, NETWORK);

        ArgumentCaptor<OtpCode> saved = ArgumentCaptor.forClass(OtpCode.class);
        verify(codes).save(saved.capture());
        assertThat(saved.getValue().getTargetEmail())
                .as("the destination is implied by the user, so recording it would be a second copy")
                .isNull();

        ArgumentCaptor<EmailMessage> sent = ArgumentCaptor.forClass(EmailMessage.class);
        verify(email).send(sent.capture());
        assertThat(sent.getValue().to()).isEqualTo("agent@firm.nz");
        assertThat(sent.getValue().subject()).contains("sign-in code");
    }

    /**
     * The property the whole email-change flow rests on: the code goes to the address being
     * claimed, and the row remembers which address that was.
     */
    @Test
    void anEmailChangeSendsOneCodeToEachAddress() {
        service.issueEmailChange(user, "new@elsewhere.nz");

        ArgumentCaptor<OtpCode> saved = ArgumentCaptor.forClass(OtpCode.class);
        verify(codes, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(OtpCode::getPurpose, OtpCode::getTargetEmail)
                .containsExactly(tuple(OtpPurpose.EMAIL_CHANGE, "new@elsewhere.nz"),
                        tuple(OtpPurpose.EMAIL_CHANGE_CURRENT, null));

        ArgumentCaptor<EmailMessage> sent = ArgumentCaptor.forClass(EmailMessage.class);
        verify(email, times(2)).send(sent.capture());
        assertThat(sent.getAllValues()).extracting(EmailMessage::to)
                .containsExactly("new@elsewhere.nz", "agent@firm.nz");
        // Different wording, because it lands in an inbox that has never heard of us.
        assertThat(sent.getAllValues().get(0).subject()).contains("Confirm your new");
        // The owner is told where the account would go, without the address in full.
        assertThat(sent.getAllValues().get(1).textBody()).contains("n*w@elsewhere.nz", "don't share the code")
                .doesNotContain("new@elsewhere.nz");
        assertThat(codeIn(sent.getAllValues().get(0))).as("two codes, not one sent twice")
                .satisfies(c -> assertThat(encoder.matches(c, saved.getAllValues().get(0).getCodeHash())).isTrue());
    }

    private static String codeIn(EmailMessage m) {
        var found = java.util.regex.Pattern.compile("\\b\\d{6}\\b").matcher(m.textBody());
        assertThat(found.find()).isTrue();
        return found.group();
    }

    /** Asking to change an email must not cancel a sign-in code. */
    @Test
    void issuingIsScopedToItsOwnPurpose() {
        service.issueEmailChange(user, "new@elsewhere.nz");

        verify(codes).consumeOutstanding(eq(USER_ID), eq(OtpPurpose.EMAIL_CHANGE), any());
        verify(codes).consumeOutstanding(eq(USER_ID), eq(OtpPurpose.EMAIL_CHANGE_CURRENT), any());
        verify(codes, never()).consumeOutstanding(any(), eq(OtpPurpose.LOGIN), any());
    }

    /* ---------- the email-change pair (audit finding 16) ---------- */

    private OtpCode pairHalf(long id, OtpPurpose purpose, String raw) {
        OtpCode otp = new OtpCode();
        ReflectionTestUtils.setField(otp, "id", id);
        otp.setUserId(USER_ID);
        otp.setPurpose(purpose);
        otp.setCodeHash(encoder.encode(raw));
        otp.setExpiresAt(Instant.now().plusSeconds(600));
        lenient().when(codes.findFirstByUserIdAndPurposeAndConsumedAtIsNullOrderByIdDesc(USER_ID, purpose))
                .thenReturn(Optional.of(otp));
        lenient().when(attempts.reserveAttempt(id, 5)).thenReturn(true);
        return otp;
    }

    @Test
    void bothCodesTogetherAreAcceptedAndSpentTogether() {
        pairHalf(1L, OtpPurpose.EMAIL_CHANGE_CURRENT, "111111");
        pairHalf(2L, OtpPurpose.EMAIL_CHANGE, "222222").setTargetEmail("new@elsewhere.nz");
        when(attempts.consumeBoth(1L, 2L)).thenReturn(true);

        assertThat(service.verifyEmailChange(user, "111111", "222222").getTargetEmail())
                .isEqualTo("new@elsewhere.nz");
    }

    /** The code from the new mailbox is all a borrowed session can get, and it is not enough. */
    @Test
    void eitherCodeWrongSpendsNeitherButCostsAnAttemptOnBoth() {
        pairHalf(1L, OtpPurpose.EMAIL_CHANGE_CURRENT, "111111");
        pairHalf(2L, OtpPurpose.EMAIL_CHANGE, "222222");

        for (String[] pair : new String[][]{{"000000", "222222"}, {"111111", "000000"}, {"222222", "111111"}}) {
            assertThatThrownBy(() -> service.verifyEmailChange(user, pair[0], pair[1]))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessage("One of those codes is wrong or has expired");
        }
        verify(attempts, times(3)).reserveAttempt(1L, 5);
        verify(attempts, times(3)).reserveAttempt(2L, 5);
        verify(attempts, never()).consumeBoth(any(), any());
    }

    @Test
    void thePairIsRefusedOnceEitherHalfIsOutOfAttemptsOrGone() {
        pairHalf(1L, OtpPurpose.EMAIL_CHANGE_CURRENT, "111111");
        pairHalf(2L, OtpPurpose.EMAIL_CHANGE, "222222");
        when(attempts.reserveAttempt(1L, 5)).thenReturn(false);
        assertThatThrownBy(() -> service.verifyEmailChange(user, "111111", "222222"))
                .hasMessageContaining("Too many attempts");
        verify(attempts).burn(1L);

        when(codes.findFirstByUserIdAndPurposeAndConsumedAtIsNullOrderByIdDesc(
                USER_ID, OtpPurpose.EMAIL_CHANGE_CURRENT)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.verifyEmailChange(user, "111111", "222222"))
                .isInstanceOf(BadRequestException.class);
        verify(attempts, never()).consumeBoth(any(), any());
    }

    /* ---------- the request throttle ---------- */

    /** NV-03: requests were unlimited. The sixth from one network is refused before anything is sent. */
    @Test
    void theSixthCodeFromOneNetworkIsRefused() {
        when(codes.countByUserIdAndPurposeAndRequesterAndCreatedAtAfter(any(), any(), eq(NETWORK), any()))
                .thenReturn(5L);
        assertThrottled(() -> service.issueSignIn(user, OtpPurpose.LOGIN, NETWORK));
    }

    @Test
    void anotherNetworksRequestsDoNotUseUpTheOwners() {
        when(codes.countByUserIdAndPurposeAndCreatedAtAfter(any(), any(), any())).thenReturn(5L);

        assertThatCode(() -> service.issueSignIn(user, OtpPurpose.LOGIN, NETWORK)).doesNotThrowAnyException();
        verify(email).send(any());
    }

    @Test
    void theAccountHasALimitAcrossNetworks() {
        when(codes.countByUserIdAndPurposeAndCreatedAtAfter(any(), any(), any())).thenReturn(30L);
        assertThrottled(() -> service.issueSignIn(user, OtpPurpose.LOGIN, NETWORK));
    }

    /** An email change is always the signed-in user, so its limit stays per account. */
    @Test
    void theSixthEmailChangeCodeIsRefused() {
        when(codes.countByUserIdAndPurposeAndCreatedAtAfter(any(), any(), any())).thenReturn(5L);
        assertThrottled(() -> service.issueEmailChange(user, "new@elsewhere.nz"));
    }

    private void assertThrottled(org.assertj.core.api.ThrowableAssert.ThrowingCallable request) {
        assertThatThrownBy(request)
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));

        verify(codes, never()).consumeOutstanding(any(), any(), any());
        verify(codes, never()).save(any());
        verify(email, never()).send(any());
    }
}
