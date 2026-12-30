package com.pms.repository;

import com.pms.domain.LotteonInquiryAttachment;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

/** lotteon_inquiry_attachment access (FEATURE_2612_19). {@code @TenantId} filters — add no tenant condition here. */
public interface LotteonInquiryAttachmentRepository extends JpaRepository<LotteonInquiryAttachment, Long> {

    List<LotteonInquiryAttachment> findByCustomerInquiry_IdOrderBySeqAsc(Long inquiryId);

    /**
     * Attachments of one sales channel to fetch now (R6): not stored yet and inquired at or after {@code inquiredFrom}.
     * PENDING first, so a file that always fails never blocks a new one.
     */
    @EntityGraph(attributePaths = "customerInquiry")
    @Query("select a from LotteonInquiryAttachment a "
            + "where a.customerInquiry.marketplaceAccount.id = :accountId "
            + "and a.status in (com.pms.domain.LotteonInquiryAttachmentStatus.PENDING, "
            + "                 com.pms.domain.LotteonInquiryAttachmentStatus.FAILED) "
            + "and a.customerInquiry.inquiredAt >= :inquiredFrom "
            + "order by case when a.status = com.pms.domain.LotteonInquiryAttachmentStatus.PENDING then 0 else 1 end, "
            + "a.id")
    List<LotteonInquiryAttachment> findFetchable(@Param("accountId") Long accountId,
                                                 @Param("inquiredFrom") LocalDateTime inquiredFrom,
                                                 Pageable pageable);
}
