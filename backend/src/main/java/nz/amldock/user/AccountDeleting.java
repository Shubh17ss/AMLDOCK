package nz.amldock.user;

/**
 * An account is about to be deleted outright (UserService.delete, when it belongs to no other
 * entity). Published inside that transaction, just before the row goes, so a listener can clear
 * what it put on the account itself — today, the untouched AMLDOCK training rows enrolment gave it
 * ({@code nz.amldock.training.PlatformTrainingEnrolment}) and the stored files of its vetting
 * ({@code nz.amldock.user.vetting.UserVettingService}). Anything a listener removes comes back
 * if the delete is then refused, because it rolls back with it.
 */
public record AccountDeleting(Long userId) {}
