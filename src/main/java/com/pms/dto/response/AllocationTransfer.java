package com.pms.dto.response;

/**
 * Σ quantity of the {@code stock_allocation} pieces per (product × piece owner × row seller) — internal aggregate for
 * 「재고 조회」 (FEATURE_2612_06 R15 · D41). The owner gains the quantity, the row seller gives it up.
 *
 * <p>⚠️ {@code quantity} keeps the stored sign: an outgoing row's piece is negative, a return row's piece positive.
 *
 * @param ownerSellerId the piece owner; null = the undecided part of an undecided lot
 * @param rowSellerId   the seller of the row the piece belongs to; null = a row without a seller
 */
public record AllocationTransfer(Long productId, Long ownerSellerId, Long rowSellerId, long quantity) {
}
