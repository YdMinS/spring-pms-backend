package com.pms.service.inquiry;

/** The stored copy of one inquiry attachment, ready to send (FEATURE_2612_19 / D22 · R10). */
public record InquiryAttachmentFile(byte[] content, String contentType, String fileName) {
}
