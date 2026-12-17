package nz.amldock.email.ses;

/**
 * How fast this instance may send through SES, from the {@code amldock.ses.*} properties.
 *
 * <p>Nothing here is a constant on purpose. The account's rate is whatever AWS has granted (14/sec
 * at the time of writing) and it goes up on request; the number of backend instances sharing that
 * account goes up when the service scales out. Either is an environment change —
 * {@code SES_ACCOUNT_MAX_SEND_RATE}, {@code SES_INSTANCE_COUNT} — and a restart, never a code
 * change. The only fixed number in the SES path is {@link SesBulkEmailSender#MAX_ENTRIES_PER_CALL},
 * which is the API's cap on one call rather than a quota.
 *
 * <p>Each instance limits itself to its share, {@code accountMaxSendRate / instanceCount}, in
 * process (see {@link SesSendRateLimiter}). The shares add up to the account rate, so the instances
 * never exceed it together without having to coordinate.
 *
 * @param accountMaxSendRate messages per second AWS allows the whole account (each recipient is one)
 * @param instanceCount      backend instances sending through that account
 * @param urgentReserve      tokens per instance that only urgent mail (sign-in codes) may spend
 * @param urgentMaxWaitMs    longest urgent mail waits for a token before going anyway
 * @param accountMax24hSend  the account's daily quota; logged, and warned about, but not enforced
 */
public record SesRateProperties(
        double accountMaxSendRate,
        int instanceCount,
        int urgentReserve,
        long urgentMaxWaitMs,
        long accountMax24hSend
) {

    public SesRateProperties {
        if (accountMaxSendRate <= 0) {
            throw new IllegalArgumentException("amldock.ses.account-max-send-rate must be positive, got "
                    + accountMaxSendRate);
        }
        if (instanceCount < 1) {
            throw new IllegalArgumentException("amldock.ses.instance-count must be at least 1, got " + instanceCount);
        }
        if (urgentReserve < 0) {
            throw new IllegalArgumentException("amldock.ses.urgent-reserve must not be negative, got " + urgentReserve);
        }
        if (urgentMaxWaitMs < 0) {
            throw new IllegalArgumentException("amldock.ses.urgent-max-wait-ms must not be negative, got "
                    + urgentMaxWaitMs);
        }
        double perInstance = accountMaxSendRate / instanceCount;
        if (perInstance < 1) {
            throw new IllegalArgumentException(String.format(
                    "SES rate per instance is %.2f/s (%s/s over %d instances) — below 1/s nothing can be paced;"
                            + " raise amldock.ses.account-max-send-rate or lower amldock.ses.instance-count",
                    perInstance, accountMaxSendRate, instanceCount));
        }
        if (urgentReserve >= perInstance) {
            throw new IllegalArgumentException(String.format(
                    "amldock.ses.urgent-reserve (%d) must be below this instance's rate (%.2f/s),"
                            + " or ordinary mail could never be sent", urgentReserve, perInstance));
        }
    }

    /** This instance's share of the account rate, in messages per second. */
    public double perInstanceRate() {
        return accountMaxSendRate / instanceCount;
    }

    /**
     * The most recipients one standard-lane call should carry: what ordinary traffic can spend in a
     * second once the urgent reserve is set aside, never more than SES takes in one call. A bigger
     * quota therefore means bigger chunks with no code change.
     */
    public int standardChunkSize() {
        int fits = (int) Math.floor(perInstanceRate() - urgentReserve);
        return Math.max(1, Math.min(SesBulkEmailSender.MAX_ENTRIES_PER_CALL, fits));
    }
}
