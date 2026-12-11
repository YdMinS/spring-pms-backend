package com.pms.repository;

import com.pms.domain.Product;
import com.pms.domain.PurchaseRecord;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

@Repository
public interface PurchaseRecordRepository extends JpaRepository<PurchaseRecord, Long> {

    /**
     * Purchase records of the listed products in one query (purchase list grouping). The caller splits them per
     * (product × seller) — FEATURE_2610_09 D2 · D22.
     */
    List<PurchaseRecord> findByProduct_IdIn(Collection<Long> productIds);

    /**
     * Recent purchases of one product, newest first (PLAN 2609_29 D9 · FEATURE_2610_09 D7 · D25).
     * {@code sellerId} null = every seller; a value keeps only that seller's rows, and the limit applies after it.
     *
     * <p>{@code join fetch r.seller}: every row shows its seller name — waking the LAZY proxy per row would be N+1.
     * A ToOne fetch, so the limit still runs in SQL.
     */
    @Query("""
            select r from PurchaseRecord r join fetch r.seller
            where r.product.id = :productId
              and (:sellerId is null or r.seller.id = :sellerId)
            order by r.purchasedOn desc, r.id desc
            """)
    List<PurchaseRecord> findRecentByProduct(@Param("productId") Long productId,
                                             @Param("sellerId") Long sellerId,
                                             Pageable pageable);

    /**
     * Purchase lines of the given receipts in input order, product fetched (FEATURE_2610_18 D94) — the receipt list's
     * first product · line count · amount sum, the receipt detail's lines, the header edit's lines and the
     * 「영수증 나중에」 check of a day correction (FEATURE_2611_21 D25 · D26).
     */
    @Query("select r from PurchaseRecord r join fetch r.product where r.receipt.id in :receiptIds order by r.id")
    List<PurchaseRecord> findByReceiptIds(@Param("receiptIds") Collection<Long> receiptIds);

    /**
     * 원가 스냅샷용 — 그 (물품 × 판매자) 의 <b>주문일 이전</b> 최근 매입 (FEATURE_2609_28 / PLAN D20).
     *
     * <p>🔴 판매자를 조건에 넣는다. 재고는 공용이 아니고(2609_29 D4) 나간 물건은 그 판매자가 자기 돈으로
     * 들인 물건이다 — 남의 매입가를 빌려 쓰면 판매자별 손익이 서로 오염된다. 이력이 없으면
     * {@link com.pms.domain.CostBasis#LISTED} 로 내려가는 것이 맞다.
     *
     * <p>⚠️ {@code unitPrice is not null} 은 DB 가 거른다. 금액 미상 매입을 {@code 0} 으로 치면 원가가
     * 0 이 되어 손익이 통째로 망가지고, 목록에 남겨 두면 정렬 1위를 차지해 그 아래 멀쩡한 단가를 가린다.
     *
     * <p>⚠️ 정정(음수 수량) 행도 대상이다 — {@code PurchaseRecord.of} 가 음수 총액 ÷ 음수 수량으로
     * 단가를 <b>양수로</b> 유지하므로 정정 행의 단가도 그대로 쓸 수 있는 값이다.
     *
     * @param asOf 주문일. 주문 이후에 들어온 매입은 이 주문의 원가 근거가 아니다
     */
    @Query("""
            select r from PurchaseRecord r
            where r.product.id = :productId
              and r.seller.id = :sellerId
              and r.unitPrice is not null
              and r.purchasedOn <= :asOf
            order by r.purchasedOn desc, r.id desc
            """)
    List<PurchaseRecord> findLatestPriced(@Param("productId") Long productId,
                                          @Param("sellerId") Long sellerId,
                                          @Param("asOf") LocalDate asOf,
                                          Pageable pageable);
    /**
     * 그 날짜 이후의 매입 전부, 최신순 (FEATURE_2609_28 / PLAN D4 ①·②).
     *
     * <p>🔴 <b>세 조건(반영 여부·단가·수량)을 SQL 에 적지 않는다.</b> 기준가를 움직이는 판정은
     * {@link PurchaseRecord#movesBasePrice()} 하나가 소유하고, 호출자가 그 메서드로 거른다 —
     * 여기에 같은 조건을 다시 쓰면 갱신 조건과 대상 산출 조건이 갈려 "기준가는 갱신됐는데 파급
     * 대상에는 안 뜨는" 유령 상품이 생긴다. 창(window)만 DB 가 좁힌다.
     *
     * <p>{@code join fetch r.product}: 호출자가 물품 id·이름·기준가를 전부 읽는다.
     * {@code open-in-view=false} 라 LAZY 프록시면 행마다 쿼리가 나간다.
     */
    @Query("""
            select r from PurchaseRecord r join fetch r.product
            where r.purchasedOn >= :since
            order by r.purchasedOn desc, r.id desc
            """)
    List<PurchaseRecord> findPurchasedOnOrAfter(@Param("since") LocalDate since);

    /**
     * Row count for one product, shown as informational history in the product usage screen
     * (FEATURE_2609_69 / A). History never blocks deletion — it is displayed only.
     */
    long countByProductId(Long productId);

    /**
     * Move every row of this product onto another product (FEATURE_2609_69 / B, merge).
     *
     * <p>🔴 {@code clearAutomatically}/{@code flushAutomatically} are load-bearing, not decoration: a bulk
     * UPDATE bypasses the persistence context, so without them the delete guard later in the same merge
     * transaction would read a stale first-level cache, wrongly report "still linked" and roll the whole
     * merge back.</p>
     *
     * @return number of rows moved
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PurchaseRecord r SET r.product = :target WHERE r.product.id = :source")
    int reassignProduct(@Param("target") Product target, @Param("source") Long source);

    /** Receipt assignments (FEATURE_2610_19 D130) of one product — the owners' shares of its undecided rows. */
    @EntityGraph(attributePaths = {"seller", "sourceMovement"})
    @Query("select r from PurchaseRecord r where r.product.id = :productId and r.sourceMovement is not null order by r.id")
    List<PurchaseRecord> findSharesOfProduct(@Param("productId") Long productId);

    /** FEATURE_2610_19 D150 (a): the product has a receipt assignment. */
    boolean existsByProduct_IdAndSourceMovementIsNotNull(Long productId);

    /** FEATURE_2610_19 D150 (c): the product has an undecided purchase. */
    boolean existsByProduct_IdAndSellerIsNull(Long productId);

    /** Quantity already assigned from one undecided intake row (FEATURE_2610_19 D121 ① · D130 ①). */
    @Query("select coalesce(sum(r.quantity), 0) from PurchaseRecord r where r.sourceMovement.id = :movementId")
    int sumAssignedFrom(@Param("movementId") Long movementId);

    /**
     * Receipt assignments taken from the given undecided intake rows (FEATURE_2610_19 D130), record order — with the
     * receipt, for the daily view's share kinds (FEATURE_2611_16 D8) and the shares an undecided row's day correction
     * moves (FEATURE_2611_21 D13).
     */
    @EntityGraph(attributePaths = {"seller", "sourceMovement", "receipt"})
    List<PurchaseRecord> findBySourceMovementIdIn(Collection<Long> movementIds);

    /** The purchases 「매입가 넣기」 picked, with what its checks read (FEATURE_2611_16 D1 · D11 · D13 · D18). */
    @EntityGraph(attributePaths = {"product", "seller", "receipt", "sourceMovement"})
    List<PurchaseRecord> findByIdIn(Collection<Long> ids);

    /** Every receipt assignment with a positive quantity (FEATURE_2610_19 D131 — the stock balance shares). */
    @EntityGraph(attributePaths = {"seller", "sourceMovement", "product"})
    @Query("select r from PurchaseRecord r where r.sourceMovement is not null and r.quantity > 0 order by r.id")
    List<PurchaseRecord> findAllShares();

    /**
     * Undecided purchase quantity per product (FEATURE_2610_19 D115 · D129 · D130): undecided records plus their
     * assignment minus rows. {@code day} null = every day; a value = that purchase day only (D121 ① · D147).
     */
    @Query("""
            select r.product.id, coalesce(sum(r.quantity), 0L) from PurchaseRecord r
            where r.seller is null and r.product.id in :productIds
              and (:day is null or r.purchasedOn = :day)
            group by r.product.id
            """)
    List<Object[]> sumUndecidedByProduct(@Param("productIds") Collection<Long> productIds,
                                         @Param("day") LocalDate day);

    /** Same as {@link #sumUndecidedByProduct} for one purchase day, every product (FEATURE_2610_19 D147). */
    @Query("""
            select r.product.id, coalesce(sum(r.quantity), 0L) from PurchaseRecord r
            where r.seller is null and r.purchasedOn = :day
            group by r.product.id
            """)
    List<Object[]> sumUndecidedOfDay(@Param("day") LocalDate day);

    /**
     * Purchases of one product that move the registered price (FEATURE_2610_19 D144 ①): {@code movesBasePrice}
     * written as a query — reflect on, unit price present, quantity &gt; 0. The seller is not a condition.
     */
    @Query("""
            select r from PurchaseRecord r
            where r.product.id = :productId and r.reflectToBasePrice = true
              and r.unitPrice is not null and r.quantity > 0
            order by r.purchasedOn desc, r.id desc
            """)
    List<PurchaseRecord> findBasePriceMovers(@Param("productId") Long productId);

    /**
     * FEATURE_2611_17 D22: the product's purchases (quantity &gt; 0) without a unit price, record order — not the
     * correction records (FEATURE_2612_06 R4).
     */
    @Query("select r from PurchaseRecord r where r.product.id = :productId and r.quantity > 0 and r.unitPrice is null"
            + " and not exists (select c.id from StockMovement c where c.purchaseRecord.id = r.id and c.correctedMovement is not null)"
            + " order by r.id")
    List<PurchaseRecord> findUnpricedPurchases(@Param("productId") Long productId);

    /**
     * FEATURE_2611_17 D22 (start-up fill): products with a registered price that still have an unpriced purchase — not
     * a correction record (FEATURE_2612_06 R4).
     */
    @Query("select distinct r.product.id from PurchaseRecord r"
            + " where r.quantity > 0 and r.unitPrice is null and r.product.price is not null"
            + " and not exists (select c.id from StockMovement c where c.purchaseRecord.id = r.id and c.correctedMovement is not null)")
    List<Long> findPricedProductIdsWithUnpricedPurchases();

    /**
     * FEATURE_2611_21 D13: the shares of one product taken from undecided intake rows whose undecided record has that
     * purchase day, record order.
     */
    @Query("select s from PurchaseRecord s where s.product.id = :productId"
            + " and s.sourceMovement.purchaseRecord.purchasedOn = :day order by s.id")
    List<PurchaseRecord> findSharesOfUndecidedDay(@Param("productId") Long productId, @Param("day") LocalDate day);

    /**
     * FEATURE_2611_21 D13: the assignment minus rows of one product and purchase day — no seller, quantity below 0, no
     * source row ({@link PurchaseRecord#assignmentMinus}), not a correction record (FEATURE_2612_06 R4) — record order.
     */
    @Query("select r from PurchaseRecord r where r.product.id = :productId and r.purchasedOn = :day"
            + " and r.seller is null and r.quantity < 0 and r.sourceMovement is null"
            + " and not exists (select c.id from StockMovement c where c.purchaseRecord.id = r.id and c.correctedMovement is not null)"
            + " order by r.id")
    List<PurchaseRecord> findAssignmentMinuses(@Param("productId") Long productId, @Param("day") LocalDate day);
}
