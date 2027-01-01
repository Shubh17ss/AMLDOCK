package nz.amldock.document.uploadlink.dto;

/**
 * @param canCreate whether the caller may send this deal's customer a link at all
 * @param link      the latest one, or null if none was ever made
 */
public record UploadLinkViewDto(boolean canCreate, int maxFiles, long ttlMinutes, UploadLinkDto link) {}
