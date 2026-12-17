package nz.amldock.pep;

/**
 * Where one screening run stands.
 *
 * <p>{@code PENDING} and {@code IN_PROGRESS} are the queue. {@code PASSED}, {@code FAILED} and
 * {@code ERROR} are what the run concluded. {@code OVERRIDDEN} is a {@code FAILED} run a reviewer
 * has cleared by hand, with a note. {@code SUPERSEDED} is a run that never started because the
 * owner's details changed again before it was picked up. It is left out of the history, since it
 * answered nothing.
 */
public enum PepCheckStatus {
    PENDING,
    IN_PROGRESS,
    PASSED,
    FAILED,
    ERROR,
    OVERRIDDEN,
    SUPERSEDED;

    public boolean inFlight() {
        return this == PENDING || this == IN_PROGRESS;
    }
}
