package nz.amldock.document.uploadlink.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record EmailUploadLinkRequest(
        @NotBlank(message = "An email address is required")
        @Email(message = "That doesn't look like an email address")
        @Size(max = 320, message = "Email must be 320 characters or fewer")
        String email) {}
