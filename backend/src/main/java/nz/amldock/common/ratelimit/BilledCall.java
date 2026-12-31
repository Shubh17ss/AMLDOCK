package nz.amldock.common.ratelimit;

/** The calls AMLDOCK pays for one by one, each with its own daily limit in {@link BilledUsageLimit}. */
public enum BilledCall {
    /** Reading an ID with Textract. */
    ID_SCAN,
    /** Screening an owner with OpenSanctions {@code /match}. */
    PEP_CHECK,
    /** Fetching the record behind a match with OpenSanctions {@code /entities}. */
    PEP_LOOKUP,
    /** A remote identity check. AWS bills its face video and ID reading. */
    EIV_LINK
}
