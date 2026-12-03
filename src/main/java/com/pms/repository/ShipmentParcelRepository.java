package com.pms.repository;

import com.pms.domain.ParcelStatus;
import com.pms.domain.ShipmentParcel;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 실물 박스 리포지토리 (FEATURE_2609_40 / PLAN D1 · D7).
 *
 * <p>❌ Controller/다른 Service 에서 {@code save} 를 직접 부르지 말 것 — 박스 생성은
 * {@link com.pms.service.ShipmentParcelRecorder} 하나가 소유한다(유일 제약 판정이 거기 있다).
 */
public interface ShipmentParcelRepository extends JpaRepository<ShipmentParcel, Long> {

    /** UNIQUE 키(배송묶음 + 송장번호) — 발송처리·동기화 백필의 멱등성 키(D7). */
    Optional<ShipmentParcel> findByOrderShipment_IdAndInvoiceNumber(Long orderShipmentId, String invoiceNumber);

    /** 그 배송 묶음의 현재 박스 수 — 다음 {@code parcel_seq} 는 이 값 + 1 이다. */
    long countByOrderShipment_Id(Long orderShipmentId);

    /** The bundle's row with the largest {@code parcel_seq} — the next one is that + 1 (FEATURE_2611_35 R18). */
    Optional<ShipmentParcel> findTopByOrderShipment_IdOrderByParcelSeqDesc(Long orderShipmentId);

    List<ShipmentParcel> findByOrderShipment_IdOrderByParcelSeqAsc(Long orderShipmentId);

    // ── 포장 콘솔 (FEATURE_2609_40 / 03) ──────────────────────────────────────

    /**
     * Finds the parcel rows of one invoice number — the packing scan entry (PLAN 2609_40 D9). The unique key is
     * (delivery bundle, invoice number), so several bundles may share one invoice: a box packed for different sellers
     * (FEATURE_2612_02 D8). The packing scan opens every PENDING row of the list together; ClaimWorkServiceImpl still
     * takes the first row.
     */
    List<ShipmentParcel> findByInvoiceNumberOrderByIdAsc(String invoiceNumber);

    /** 배송 묶음 여러 개의 박스를 한 번에 — 작업 목록이 묶음별 총 박스 수를 셀 때 쓴다(N+1 금지). */
    List<ShipmentParcel> findByOrderShipment_IdIn(Collection<Long> orderShipmentIds);

    /**
     * One parcel with its order — the 「오늘 완료」 entry of the shared order detail (FEATURE_2611_07 / PLAN D30). A query,
     * not {@code findById}, so the tenant filter applies.
     */
    @EntityGraph(attributePaths = {"orderShipment", "orderShipment.order"})
    Optional<ShipmentParcel> findWithOrderById(Long id);

    /** The parcels of several shipment bundles with their box, in one read — the shared order detail chips (D23). */
    @EntityGraph(attributePaths = {"orderShipment", "boxPackage"})
    List<ShipmentParcel> findWithBoxByOrderShipment_IdIn(Collection<Long> orderShipmentIds);

    /**
     * 상태별 박스 + 판매자 필터 — 작업 대상 목록(D16).
     *
     * <p>🔴 <b>잔량 0 걸러내기는 여기서 하지 않는다</b>(D31). 잔량은 {@code STOCK_OUT} 합계라
     * SQL 로 재현하는 순간 두 번째 계산기가 생긴다(D28) — 거르는 것은 서비스다.
     *
     * <p>⚠️ 판매자는 {@code 박스 → 배송묶음 → 주문 → 계정 → 판매자} 로 해석한다(출고 화면과 같은 축).
     */
    @Query("""
            select p from ShipmentParcel p
              join p.orderShipment s
              join s.order o
              join o.marketplaceAccount a
              join a.seller sel
             where p.status = :status
               and (:sellerId is null or sel.id = :sellerId)
             order by p.id asc
            """)
    List<ShipmentParcel> findByStatusAndSeller(@Param("status") ParcelStatus status,
                                               @Param("sellerId") Long sellerId);

    // ── 절약 집계 (FEATURE_2609_41 / 01) ──────────────────────────────────────

    /**
     * 기간 안에 <b>포장 완료된</b> 박스 — 절약 집계의 원천(PLAN 2609_41 S7 · S14).
     *
     * <p>🔴 기준일은 {@code packed_at} 이다 — 매출 화면이 쓰는 <b>주문일</b>({@code order.orderedAt})이
     * 아니다. 절약은 포장이라는 행위에서 발생하므로 주문일 기준 달에 붙이면 "이번 달에 아낀 돈"에 답할 수 없다.
     * 상한은 매출 쿼리와 같게 <b>배타</b>(다음 날 00:00)다.
     *
     * <p>🔴 {@code nativeQuery} 로 바꾸지 말 것: {@code ShipmentParcel}·{@code OrderShipment} 는
     * {@code @TenantId} 라 JPQL 에서만 테넌트 필터가 자동으로 붙는다(수동 tenant 조건도 넣지 않는다).
     *
     * <p>⚠️ 판매자는 {@code 박스 → 배송묶음 → 주문 → 계정 → 판매자} 로 내려간다({@link #findByStatusAndSeller}
     * 와 같은 축). 채널 옵션을 경유하면 채널 전용·미매핑 옵션의 박스가 통째로 빠진다.
     *
     * <p>⚠️ {@code join fetch} 는 N+1 방지다 — 배송묶음(배송비 판정, S3)·주문(플랫폼, S15)·상자(치수·종류)를
     * 박스마다 다시 읽지 않는다.
     */
    @Query("""
            select p from ShipmentParcel p
              join fetch p.orderShipment s
              join fetch s.order o
              left join fetch p.boxPackage box
              join o.marketplaceAccount a
              join a.seller sel
             where p.status = :status
               and p.packedAt >= :from and p.packedAt < :toExclusive
               and (:sellerId is null or sel.id = :sellerId)
             order by p.id asc
            """)
    List<ShipmentParcel> findPackedBetween(@Param("status") ParcelStatus status,
                                           @Param("from") LocalDateTime from,
                                           @Param("toExclusive") LocalDateTime toExclusive,
                                           @Param("sellerId") Long sellerId);

    // ── Shipping cost report (FEATURE_2611_35 / 03) ─────────────────────────

    /**
     * Parcels of the 「택배비 내역」 report, with order, account and seller in one read (FEATURE_2611_35 D9 · D25).
     *
     * <p>A packed parcel counts on its {@code packedAt}; a pending one on its {@code createdAt}. The upper bound is
     * exclusive (next day 00:00). JPQL, not a native query, so the tenant filter applies.
     */
    @Query("""
            select p from ShipmentParcel p
              join fetch p.orderShipment s
              join fetch s.order o
              join fetch o.marketplaceAccount a
              join fetch a.seller sel
             where (p.status = :packed and p.packedAt >= :from and p.packedAt < :toExclusive)
                or (p.status = :pending and p.createdAt >= :from and p.createdAt < :toExclusive)
             order by p.id asc
            """)
    List<ShipmentParcel> findForShippingCost(@Param("packed") ParcelStatus packed,
                                             @Param("pending") ParcelStatus pending,
                                             @Param("from") LocalDateTime from,
                                             @Param("toExclusive") LocalDateTime toExclusive);
}
