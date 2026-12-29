package nz.amldock.user;

/**
 * The two facts that decide whether an access token still holds: its version claim must equal
 * {@code tokenVersion}, and the row must be active. Asked twice per token, once of the account
 * ({@code tv}) and once of the seat the session is in ({@code mv}).
 */
public record TokenState(int tokenVersion, boolean active) {}
