package nz.amldock.common.exception;

import org.springframework.http.HttpStatus;

/**
 * Onboarding an address that only switched-off accounts hold, without saying whether this is one of
 * those people coming back or someone new (V78). The client asks the creator, then retries with
 * {@code reactivateUserId} or {@code asNewUser}. Answered as a 409 whose {@code error} is
 * {@link #CODE}, so the client can tell it from any other conflict.
 */
public class InactiveAccountExistsException extends ApiException {

    public static final String CODE = "INACTIVE_ACCOUNT_EXISTS";

    public InactiveAccountExistsException(String message) {
        super(HttpStatus.CONFLICT, message);
    }
}
