package nz.amldock.pep;

/**
 * A call to OpenSanctions that did not produce an answer.
 *
 * <p>{@code retryable} says whether trying again later could plausibly work: a timeout, a 5xx or
 * a 429 could; a 401 (bad key) or a 400 (a request we built wrong) will fail the same way every
 * time, so the run settles as ERROR at once rather than burning its retries.
 */
public class OpenSanctionsException extends RuntimeException {

    private final boolean retryable;

    public OpenSanctionsException(String message, boolean retryable, Throwable cause) {
        super(message, cause);
        this.retryable = retryable;
    }

    public boolean retryable() {
        return retryable;
    }
}
