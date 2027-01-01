package nz.amldock.document.uploadlink.dto;

/** Where to PUT one file's bytes, and the Content-Type it must be sent with. */
public record GuestUploadDto(Long fileId, String uploadUrl, String requiredContentType, int expiresInSeconds) {}
