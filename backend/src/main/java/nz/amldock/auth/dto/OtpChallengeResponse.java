package nz.amldock.auth.dto;

/**
 * What starting a sign-in hands back. The client sends {@code challenge} with the emailed code; a
 * code can only be tried by the request that asked for it.
 *
 * <p>Returned for every address on the passwordless route, account or not, so it says nothing about
 * who has one.
 */
public record OtpChallengeResponse(String challenge) {}
