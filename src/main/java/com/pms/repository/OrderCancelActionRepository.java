package com.pms.repository;

import com.pms.domain.OrderCancelAction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

/**
 * order_cancel_action 접근 (FEATURE_2609_25).
 *
 * <p>No history screen (PLAN D17). The one finder is {@link #findCancelRequestedAccountIds} — the master detail tag 「주문 취소 요청 완료」 (FEATURE_2612_12 / D29 · D30).
 * 중복 취소 가드도 없다(D: 동시성) — 접수 단위 가드가 성립하지 않아 버튼 비활성 + 확인 다이얼로그가 방어다.
 * ⚠️ {@code @TenantId} 가 SELECT 를 자동 필터하므로 쿼리에 tenant 조건을 직접 넣지 않는다.
 */
public interface OrderCancelActionRepository extends JpaRepository<OrderCancelAction, Long> {

    /** FEATURE_2612_12 / D29 · R6: the marketplace account ids (distinct, ascending) of this master's order lines with a succeeded seller cancel the order sync has not read yet — 11st · LotteON: cancel qty below order qty · Coupang shipment stop (receipt type STOP_SHIPMENT or unread): hold qty above 0. A Coupang instant cancel (CANCEL) never counts. */
    @Query("select distinct acc.id as accountId from OrderCancelAction a"
            + " join a.orderLine l"
            + " join l.order o"
            + " join o.marketplaceAccount acc"
            + " join l.productListingOption plo"
            + " join plo.masterProductOption mo"
            + " where mo.masterProduct.id = :masterProductId"
            + " and a.succeeded = true"
            + " and ((a.receiptType in ('ELEVENST_SALE_REFUSAL', 'LOTTEON_SELLER_CANCEL') and l.cancelQty < l.orderQty)"
            + " or ((a.receiptType is null or a.receiptType = 'STOP_SHIPMENT') and l.holdQty > 0))"
            + " order by accountId")
    List<Long> findCancelRequestedAccountIds(@Param("masterProductId") Long masterProductId);
}
