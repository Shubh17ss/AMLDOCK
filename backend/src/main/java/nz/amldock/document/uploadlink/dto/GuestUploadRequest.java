package nz.amldock.document.uploadlink.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record GuestUploadRequest(
        @NotBlank @Size(max = 1024) String filename,
        @Positive(message = "This file is empty") long sizeBytes) {}
