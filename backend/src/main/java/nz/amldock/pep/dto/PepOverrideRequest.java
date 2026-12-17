package nz.amldock.pep.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Clearing a failed screen by hand. The note is the reviewer's reason, and it is required. */
public record PepOverrideRequest(@NotBlank @Size(min = 3, max = 4000) String note) {
}
