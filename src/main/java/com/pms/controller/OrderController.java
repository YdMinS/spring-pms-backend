package com.pms.controller;

import com.pms.dto.common.ResponseDTO;
import com.pms.dto.request.OrderRefreshRequest;
import com.pms.dto.response.OrderDetailResponse;
import com.pms.dto.response.OrderItemResponse;
import com.pms.dto.response.OrderMonthResponse;
import com.pms.dto.response.OrderSyncResponse;
import com.pms.dto.response.SyncTargetResponse;
import com.pms.service.coupang.OrderQueryService;
import com.pms.service.coupang.OrderRefreshResult;
import com.pms.service.coupang.OrderRefreshService;
import com.pms.service.coupang.OrderSyncFacade;
import com.pms.service.coupang.OrderSyncFacade.OrderSyncResult;
import com.pms.service.coupang.OrderSyncPreset;
import com.pms.service.coupang.SyncTargetService;
import com.pms.service.order.OrderDetailService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 주문 조회 + 동기화 트리거 API. 인증된 사용자(로그인) 대상 — 권한은 SecurityConfig 의 anyRequest().authenticated() 적용.
 *
 * 동기화는 반드시 {@link OrderSyncFacade}(단일 진입점)만 호출한다(중복 로직 금지).
 */
@RestController
@RequestMapping("/api/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderQueryService queryService;
    private final OrderSyncFacade syncFacade;
    private final SyncTargetService syncTargetService;
    private final OrderRefreshService orderRefreshService;
    private final OrderDetailService orderDetailService;

    /**
     * 주문 목록 조회. sellerId 없으면 전체.
     * from·to(yyyy-MM-dd)를 함께 주면 그 기간(결제일 기준, 양끝 포함)을, 없으면 최근 sync-days 를 반환한다.
     * 둘 중 하나만 주거나 from > to 면 400.
     */
    @GetMapping
    public ResponseEntity<ResponseDTO<List<OrderItemResponse>>> list(
            @RequestParam(required = false) Long sellerId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ResponseEntity.ok(ResponseDTO.success(queryService.list(sellerId, from, to)));
    }

    /** One order line as a list row — opened from the 「재고 부족 주문」 alert (FEATURE_2612_03 D52). Same role as the list. Unknown line = 404. */
    @GetMapping("/lines/{orderLineId}")
    public ResponseEntity<ResponseDTO<OrderItemResponse>> row(@PathVariable Long orderLineId) {
        return ResponseEntity.ok(ResponseDTO.success(orderDetailService.rowByOrderLine(orderLineId)));
    }

    /**
     * The shared order detail of the order this line belongs to (FEATURE_2611_07 / PLAN D17 · D18 · D22 · D30) —
     * opened from 「주문내역」 · 「출고관리」. Same role as the list (any logged-in user). Unknown line = 404.
     */
    @GetMapping("/lines/{orderLineId}/detail")
    public ResponseEntity<ResponseDTO<OrderDetailResponse>> detail(@PathVariable Long orderLineId) {
        return ResponseEntity.ok(ResponseDTO.success(orderDetailService.byOrderLine(orderLineId)));
    }

    /**
     * 주문이 존재하는 달과 건수(최신순). 기간 드롭다운이 데이터 없는 달을 라벨링하는 데 쓴다.
     * 판매자 필터와 무관한 전체 기준이며, 데이터가 없으면 빈 배열.
     */
    @GetMapping("/months")
    public ResponseEntity<ResponseDTO<List<OrderMonthResponse>>> months() {
        return ResponseEntity.ok(ResponseDTO.success(queryService.months()));
    }

    /**
     * 동기화 트리거(새로고침). 동기화 후 목록까지 함께 반환(클라 추가 GET 불필요).
     * 우선순위: accountId(단건) > sellerId(셀러 단위) > 전체.
     *
     * <p>{@code preset} 은 주문 조회의 상태·창을 고른다 — 생략하면 {@code QUICK}(활성 2상태)이다.
     * 🔴 <b>기본값이 뒤집혔다</b>(FEATURE_2609_49 / D6): 예전 기본은 전 상태였다. 버튼 한 번의 쿠팡
     * 왕복이 14 → 6~7 로 줄어드는 대신, <b>종결 상태 전이(배송완료)는 버튼으로 즉시 확인되지 않는다</b> —
     * 새벽 3시 전량 리컨실 스케줄({@code OrderSyncScheduler})이 따라잡는다.
     * <p>취소 보정·클레임·문의 단계는 프리셋과 무관하게 전부 돈다.
     * ⚠️ <b>계정 단건(accountId)에만 적용된다</b>(2609_16 D4) — 셀러/전체 경로는 항상 QUICK 이다.
     */
    @PostMapping("/sync")
    public ResponseEntity<ResponseDTO<OrderSyncResponse>> sync(
            @RequestParam(required = false) Long sellerId,
            @RequestParam(required = false) Long accountId,
            @RequestParam(required = false, defaultValue = "QUICK") OrderSyncPreset preset) {
        OrderSyncResult result = (accountId != null) ? syncFacade.sync(accountId, preset)
                : (sellerId != null) ? syncFacade.syncBySeller(sellerId)
                : syncFacade.syncAll();
        return ResponseEntity.ok(ResponseDTO.success(
                new OrderSyncResponse(result, queryService.list(sellerId, null, null))));
    }

    /**
     * 기간 지정 주문 불러오기 (과거 달 백필). 계정 1건 단위 — 여러 계정은 클라이언트가 순차 호출한다.
     * 정기 동기화와 달리 취소 보정·동기화 상태 기록을 하지 않는다(FEATURE_2609_10 D4·D5).
     * accountId/from/to 는 전부 필수이며, from > to 이거나 간격이 31일 이상이면 400.
     */
    @PostMapping("/sync/period")
    public ResponseEntity<ResponseDTO<OrderSyncResult>> syncPeriod(
            @RequestParam Long accountId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ResponseEntity.ok(ResponseDTO.success(syncFacade.syncPeriod(accountId, from, to)));
    }

    /**
     * 선택한 주문을 쿠팡에서 다시 읽어 로컬 상태를 맞춘다 (FEATURE_2609_50).
     *
     * 정기·야간 동기화의 조회 창(주문일 기준)을 벗어나 고착된 주문을 손으로 푸는 수단이다.
     * 쿠팡 단건 조회는 상태·날짜 조건이 없어 며칠이 지난 주문도 잡힌다.
     * 한 번에 주문 50건까지(라인 수가 아니다 — 같은 주문의 여러 줄은 1건으로 센다).
     *
     * <p>🔴 {@link OrderSyncFacade} 를 거치지 않는다 — 파사드는 계정 단위 전량 동기화의 단일
     * 진입점이라 계정 락·동기화 상태 기록이 딸려 온다(D4 가 깨진다). 이건 주문 단위 조회다.
     */
    @PostMapping("/refresh")
    public ResponseEntity<ResponseDTO<OrderRefreshResult>> refresh(
            @Valid @RequestBody OrderRefreshRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(orderRefreshService.refresh(request)));
    }

    /**
     * 동기화 대상 채널 목록(진행 표시·재시도용). 자격증명은 포함하지 않는다.
     * sellerId 없으면 전체. 대상이 없으면 빈 배열.
     */
    @GetMapping("/sync/targets")
    public ResponseEntity<ResponseDTO<List<SyncTargetResponse>>> syncTargets(
            @RequestParam(required = false) Long sellerId) {
        return ResponseEntity.ok(ResponseDTO.success(syncTargetService.list(sellerId)));
    }
}
