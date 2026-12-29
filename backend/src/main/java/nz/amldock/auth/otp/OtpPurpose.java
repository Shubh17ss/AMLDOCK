package nz.amldock.auth.otp;

/**
 * What a one-time code is for.
 *
 * <p>Codes are scoped by purpose everywhere — issuing, finding and consuming all key on
 * {@code (userId, purpose)} — so a code issued for one of these can never be spent on another, and
 * requesting one does not invalidate the others.
 *
 * <p>Stored as a string in {@code otp_code.purpose}, which carries no CHECK constraint, so this
 * enum is the only place the set is defined.
 */
public enum OtpPurpose {
    /** Passwordless email + OTP login for all non-ROOT roles. */
    LOGIN,
    /** Second factor after a successful ROOT password check on the admin route. */
    ADMIN_LOGIN,
    /**
     * Proof that a new email address reaches the person asking to move to it.
     *
     * <p>Half of the proof an email change takes; {@link #EMAIL_CHANGE_CURRENT} is the other. The
     * only purpose whose code is <em>not</em> sent to the user's current address — that is
     * the whole point of it, and the reason {@link OtpCode#getTargetEmail()} exists. Since email is
     * the login credential here, a code sent to the address being claimed is what makes the claim
     * mean anything.
     */
    EMAIL_CHANGE,
    /**
     * Proof that whoever is moving an account still holds its current address. The address is the
     * whole credential here, so without this a borrowed session could move the account to another
     * mailbox and keep it (audit finding 16).
     */
    EMAIL_CHANGE_CURRENT
}
