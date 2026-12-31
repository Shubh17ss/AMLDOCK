package nz.amldock.user.vetting.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** Presign request for a vetting document. Any content type is accepted — only the size cap applies. */
public record VettingUploadUrlRequest(
        @NotBlank @Size(max = 512) String filename,
        @NotBlank @Size(max = 255) String contentType,
        @Positive long sizeBytes
) {}
