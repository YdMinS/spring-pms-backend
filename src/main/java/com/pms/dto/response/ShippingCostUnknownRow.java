package com.pms.dto.response;

/**
 * One 「금액 모름」 parcel (FEATURE_2612_01 §3-4).
 */
public record ShippingCostUnknownRow(Long parcelId,
                                     String packedDate,
                                     String sellerName,
                                     String platform,
                                     String accountAlias,
                                     String externalOrderId,
                                     String invoiceNumber,
                                     String carrierCode,
                                     String carrierName,
                                     String reason,
                                     String reasonText,
                                     boolean carrierPickable) {
}
