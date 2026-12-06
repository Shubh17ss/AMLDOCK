package nz.amldock.user;

/**
 * An account just gained a working seat in a reporting entity: it joined one, a seat of its was
 * switched back on, or a seat changed role or branch.
 *
 * <p>Published by {@link MembershipService} inside the transaction that made the change, so a
 * listener that writes runs in that same transaction and commits or rolls back with it. The user
 * package raises it without knowing who listens — today, AMLDOCK-wide training enrolment
 * ({@code nz.amldock.training.PlatformTrainingEnrolment}).
 */
public record SeatActivated(Long userId) {}
