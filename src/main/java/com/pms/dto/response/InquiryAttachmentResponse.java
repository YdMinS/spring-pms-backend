package com.pms.dto.response;

/**
 * One file a customer attached to an inquiry, in the inquiry detail and in the retry answer (FEATURE_2612_19 / D22).
 *
 * <p>🔴 Never add the storage address, the LotteON address or the LotteON file number here — a screen reads the file
 * only through {@code GET /api/inquiries/{id}/attachments/{attachmentId}/file}.
 *
 * @param id             our attachment number
 * @param seq            order within the inquiry, from 1
 * @param stored         we have a copy
 * @param image          the copy is JPEG, PNG, GIF or WEBP; false without a copy
 * @param failureMessage text to show without a copy; null with one
 * @param retryable      a retry may fetch it from LotteON again
 */
public record InquiryAttachmentResponse(Long id, int seq, boolean stored, boolean image, String failureMessage,
                                        boolean retryable) {
}
