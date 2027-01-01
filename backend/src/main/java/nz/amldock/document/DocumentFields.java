package nz.amldock.document;

import jakarta.persistence.Column;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.MappedSuperclass;
import nz.amldock.common.audit.BaseEntity;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Every column a document row carries, spelled once — see {@link nz.amldock.deal.DealFields}.
 *
 * <p>Note {@code s3Key} is declared {@code unique = true} below. That attribute only ever fed
 * schema <em>generation</em>, which is off here ({@code ddl-auto: validate}), and Flyway owns the
 * real constraint. It stays true of the {@code document} table and is deliberately not created on
 * the per-version copy, where several versions legitimately name the same object.
 */
@MappedSuperclass
public abstract class DocumentFields extends BaseEntity {

    @Column(name = "s3_key", nullable = false, unique = true, length = 1024)
    private String s3Key;

    @Column(name = "original_filename", nullable = false, length = 512)
    private String originalFilename;

    @Column(name = "content_type", nullable = false)
    private String contentType;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Enumerated(EnumType.STRING)
    @Column(name = "document_type", nullable = false, length = 64)
    private DocumentType documentType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private DocumentStatus status = DocumentStatus.PENDING;

    @Column(name = "deal_id")
    private Long dealId;

    @Column(name = "ownership_node_id")
    private Long ownershipNodeId;

    /**
     * The person this scan identifies (V32). Front and back of one card share it, which is what
     * makes two images count as a single individual. Null for every non-identity document.
     */
    @Column(name = "beneficial_owner_id")
    private Long beneficialOwnerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "id_side", length = 8)
    private IdSide idSide;

    @Column(name = "uploaded_by_user_id", nullable = false)
    private Long uploadedByUserId;

    /**
     * The customer upload link this file came through (V96), or null for one staff uploaded.
     * {@link #uploadedByUserId} is then whoever made the link, not whoever sent the file.
     */
    @Column(name = "upload_link_id")
    private Long uploadLinkId;

    @Enumerated(EnumType.STRING)
    @Column(name = "ocr_status", nullable = false, length = 32)
    private OcrStatus ocrStatus = OcrStatus.NOT_APPLICABLE;

    @Column(name = "ocr_provider")
    private String ocrProvider;

    @Column(name = "ocr_raw_text", columnDefinition = "text")
    private String ocrRawText;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "ocr_fields", columnDefinition = "jsonb")
    private String ocrFields;

    @Column(name = "ocr_confidence")
    private BigDecimal ocrConfidence;

    @Column(name = "ocr_completed_at")
    private Instant ocrCompletedAt;

    /* ---------- queue mechanics (V30) ---------- */

    @Column(name = "ocr_attempt_count", nullable = false)
    private int ocrAttemptCount;

    /** When this row next becomes claimable. Null means immediately. */
    @Column(name = "ocr_next_attempt_at")
    private Instant ocrNextAttemptAt;

    @Column(name = "ocr_error", columnDefinition = "text")
    private String ocrError;

    /** Set when a worker claims the row; its age is what makes an abandoned claim collectable. */
    @Column(name = "ocr_claimed_at")
    private Instant ocrClaimedAt;

    public String getS3Key() { return s3Key; }
    public void setS3Key(String v) { this.s3Key = v; }
    public String getOriginalFilename() { return originalFilename; }
    public void setOriginalFilename(String v) { this.originalFilename = v; }
    public String getContentType() { return contentType; }
    public void setContentType(String v) { this.contentType = v; }
    public long getSizeBytes() { return sizeBytes; }
    public void setSizeBytes(long v) { this.sizeBytes = v; }
    public DocumentType getDocumentType() { return documentType; }
    public void setDocumentType(DocumentType v) { this.documentType = v; }
    public DocumentStatus getStatus() { return status; }
    public void setStatus(DocumentStatus v) { this.status = v; }
    public Long getDealId() { return dealId; }
    public void setDealId(Long v) { this.dealId = v; }
    public Long getOwnershipNodeId() { return ownershipNodeId; }
    public void setOwnershipNodeId(Long v) { this.ownershipNodeId = v; }
    public Long getBeneficialOwnerId() { return beneficialOwnerId; }
    public void setBeneficialOwnerId(Long v) { this.beneficialOwnerId = v; }
    public IdSide getIdSide() { return idSide; }
    public void setIdSide(IdSide v) { this.idSide = v; }
    public Long getUploadedByUserId() { return uploadedByUserId; }
    public void setUploadedByUserId(Long v) { this.uploadedByUserId = v; }
    public Long getUploadLinkId() { return uploadLinkId; }
    public void setUploadLinkId(Long v) { this.uploadLinkId = v; }
    public OcrStatus getOcrStatus() { return ocrStatus; }
    public void setOcrStatus(OcrStatus v) { this.ocrStatus = v; }
    public String getOcrProvider() { return ocrProvider; }
    public void setOcrProvider(String v) { this.ocrProvider = v; }
    public String getOcrRawText() { return ocrRawText; }
    public void setOcrRawText(String v) { this.ocrRawText = v; }
    public String getOcrFields() { return ocrFields; }
    public void setOcrFields(String v) { this.ocrFields = v; }
    public BigDecimal getOcrConfidence() { return ocrConfidence; }
    public void setOcrConfidence(BigDecimal v) { this.ocrConfidence = v; }
    public Instant getOcrCompletedAt() { return ocrCompletedAt; }
    public void setOcrCompletedAt(Instant v) { this.ocrCompletedAt = v; }
    public int getOcrAttemptCount() { return ocrAttemptCount; }
    public void setOcrAttemptCount(int v) { this.ocrAttemptCount = v; }
    public Instant getOcrNextAttemptAt() { return ocrNextAttemptAt; }
    public void setOcrNextAttemptAt(Instant v) { this.ocrNextAttemptAt = v; }
    public String getOcrError() { return ocrError; }
    public void setOcrError(String v) { this.ocrError = v; }
    public Instant getOcrClaimedAt() { return ocrClaimedAt; }
    public void setOcrClaimedAt(Instant v) { this.ocrClaimedAt = v; }

    /**
     * The id of the document these columns describe.
     *
     * <p>On the live entity that is the row's own id; on the deal's per-version copy it is
     * the id of the row that was frozen, not the copy's. DTOs built from either side have to
     * agree on what an id means — an edge naming a node, a link naming a deal — so this is the
     * one they read, and {@code getId()} stays each table's own primary key.
     */
    public abstract Long getDocumentId();
}
