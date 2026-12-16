package nz.amldock.user.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

/** {@code POST /users/email-matches}: the address being onboarded, and the entity it joins (ROOT's pick). */
public record EmailMatchRequest(
        @NotBlank @Email String email,
        Long realEstateFirmId
) {}
