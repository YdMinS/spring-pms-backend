package com.pms.domain;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.TenantId;

import java.time.LocalDateTime;

/**
 * One file a customer attached to one LotteON seller inquiry (FEATURE_2612_19 / D18, changeset 145).
 *
 * <p>Natural key = UNIQUE(customer_inquiry_id, file_id). The neutral {@link CustomerInquiry} gets no LotteON column and
 * no reverse reference. The file name and size LotteON sends are not stored — only the extension.
 *
 * <p>Written only through {@code LotteonInquiryAttachmentRecorder}. A row is never deleted, and once {@link #hasCopy()}
 * is true the file is never fetched from LotteON again (D23 · D30).
 */
@Entity
@Table(name = "lotteon_inquiry_attachment",
        uniqueConstraints = @UniqueConstraint(name = "uq_lotteon_inquiry_attachment",
                columnNames = {"customer_inquiry_id", "file_id"}))
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
public class LotteonInquiryAttachment extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Tenant dimension (2609_26 D25). Hibernate sets it on INSERT and filters SELECTs — never set it by hand.
    @TenantId
    @Column(name = "tenant_id", nullable = false)
    private Long tenantId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "customer_inquiry_id", nullable = false)
    private CustomerInquiry customerInquiry;

    /** LotteON file number ({@code fileId}). */
    @Column(name = "file_id", nullable = false, length = 100)
    private String fileId;

    /** LotteON download address ({@code atflOpenApiUrl}) — server only, never sent to a screen (D3 · D22). */
    @Column(name = "open_api_url", nullable = false, length = 200)
    private String openApiUrl;

    /** Extension of the original file name, as sent; null when it has none (R9). */
    @Column(name = "file_ext", length = 10)
    private String fileExt;

    /** Order within the inquiry, from 1. Part of the storage key — never changes once set (D26). */
    @Column(name = "seq", nullable = false)
    private int seq;

    /** Key of our copy in the private bucket; null = no copy. */
    @Column(name = "stored_key")
    private String storedKey;

    /** Type decided by the bytes, not by LotteON's header (D19). */
    @Column(name = "content_type", length = 50)
    private String contentType;

    @Column(name = "stored_at")
    private LocalDateTime storedAt;

    /** LotteON's own text of the last failure; null after a success or when LotteON gave none (R3). */
    @Column(name = "failure_reason", length = 500)
    private String failureReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private LotteonInquiryAttachmentStatus status;

    /** Stored once — the single test for it (D23 · D30). Stays true even if a person deleted the object in the bucket. */
    public boolean hasCopy() {
        return storedKey != null;
    }
}
