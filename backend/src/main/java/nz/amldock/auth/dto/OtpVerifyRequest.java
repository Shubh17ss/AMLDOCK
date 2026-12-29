package nz.amldock.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Step 2 of email/admin OTP login: email, the one-time code, and the challenge step 1 returned
 * ({@link OtpChallengeResponse}).
 */
public record OtpVerifyRequest(
        @NotBlank @Email String email,
        @NotBlank String code,
        @NotBlank(message = "This sign-in has expired — request a new code")
        @Size(max = 100) String challenge
) {}
