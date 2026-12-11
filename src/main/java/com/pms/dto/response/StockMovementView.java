package com.pms.dto.response;

import com.pms.domain.StockMovementType;
import com.pms.domain.StockReason;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * One row of the physical stock ledger (FEATURE_2609_28). Quantity is signed as stored.
 *
 * <p>{@code sellerId}/{@code sellerName} = whose stock moved (PLAN 2609_29 D4). null = 「판매자 미정」: an undecided
 * intake row or an outbound row that used one (FEATURE_2610_19 D105 · D124).
 *
 * <p>{@code notices} = the outbound confirm's 「○○ 재고 N개 사용(채무 ₩M)」 lines for this row (FEATURE_2610_19
 * D49 · D137); empty everywhere else.
 *
 * <p>{@code imageUrl} = the product's representative photo ({@code product.image_url}) as stored; null = none
 * (FEATURE_2611_02 D8).
 *
 * <p>In a history filtered by a seller: {@code ownQuantity} = how much that seller's stock moved, corrections included;
 * {@code shareNote} = what an order outbound row borrowed from or lent to other sellers (「빌림 5 (B상사)」 ·
 * 「빌려줌 5 (A상사)」); {@code orderNote} = 「주문 {order number} · {count}개」. null everywhere else (FEATURE_2612_06 D45 ·
 * D46 · D48).
 *
 * <p>{@code mergedRows} = the ledger rows this row merged — the row itself and its correction rows, each with its own
 * day and quantity, day then id ascending — when it merged at least one correction; empty everywhere else
 * (FEATURE_2612_06 D49).
 */
public record StockMovementView(
        Long id,
        Long productId,
        String productName,
        String imageUrl,
        Long sellerId,
        String sellerName,
        StockMovementType movementType,
        int quantity,
        StockReason reason,
        String reasonNote,
        BigDecimal unitPrice,
        Long orderLineId,
        Long orderClaimId,
        Long purchaseRecordId,
        LocalDate movedOn,
        String createdBy,
        List<String> notices,
        Integer ownQuantity,
        String shareNote,
        String orderNote,
        List<MergedRow> mergedRows
) {
    /** One ledger row a history row merged — its own values, not merged (FEATURE_2612_06 D49 · R22). */
    public record MergedRow(Long movementId, LocalDate movedOn, StockMovementType movementType, StockReason reason, int quantity) {}
}
