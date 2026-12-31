package nz.amldock.user.vetting.dto;

import nz.amldock.user.vetting.UserVettingDocument;

import java.time.Instant;

public record UserVettingDocumentDto(
        Long id,
        String originalFilename,
        String contentType,
        long sizeBytes,
        /** Null once the uploader's account has been deleted. */
        String uploadedByName,
        Instant createdAt
) {
    public static UserVettingDocumentDto from(UserVettingDocument d, String uploadedByName) {
        return new UserVettingDocumentDto(d.getId(), d.getOriginalFilename(), d.getContentType(),
                d.getSizeBytes(), uploadedByName, d.getCreatedAt());
    }
}
