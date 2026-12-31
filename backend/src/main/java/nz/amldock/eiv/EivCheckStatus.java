package nz.amldock.eiv;

/** Keep in sync with {@code chk_eiv_check_status} (V93). */
public enum EivCheckStatus {
    /** The link is out, or its result is being collected. */
    PENDING,
    COMPLETED,
    /** The hour ran out first. */
    EXPIRED,
    /** Replaced by a newer link, or the deal was verified or closed first. */
    CANCELLED
}
