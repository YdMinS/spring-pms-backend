package com.pms.domain;

/** State of our copy of one {@link LotteonInquiryAttachment} (FEATURE_2612_19 / D18). */
public enum LotteonInquiryAttachmentStatus {

    /** Not fetched yet. */
    PENDING,
    /** Our copy is stored. */
    STORED,
    /** The last fetch failed; it may be fetched again. */
    FAILED,
    /** Over the 20MB limit; never fetched again. */
    TOO_LARGE
}
