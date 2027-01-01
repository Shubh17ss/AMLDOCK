package nz.amldock.document.uploadlink;

public enum UploadLinkStatus {
    /** Takes files. */
    WORKING,
    /** Took as many files as it may. */
    FULL,
    /** Past its time. */
    EXPIRED,
    /** Ended early by staff, or (to a customer) its deal no longer takes documents. */
    STOPPED
}
