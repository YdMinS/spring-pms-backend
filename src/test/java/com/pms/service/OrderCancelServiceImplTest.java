package com.pms.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pms.config.CoupangProperties;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.OrderCancelAction;
import com.pms.domain.CoupangOrderLine;
import com.pms.domain.ElevenstOrderLine;
import com.pms.domain.OrderCancelReason;
import com.pms.domain.Order;
import com.pms.domain.OrderLine;
import com.pms.domain.OrderShipment;
import com.pms.domain.OrderStatus;
import com.pms.domain.Platform;
import com.pms.domain.Seller;
import com.pms.dto.request.OrderCancelRequest;
import com.pms.fixture.MarketplaceAccountFixture;
import com.pms.repository.CoupangOrderLineRepository;
import com.pms.repository.ElevenstOrderLineRepository;
import com.pms.repository.OrderCancelActionRepository;
import com.pms.repository.OrderLineRepository;
import com.pms.service.coupang.CoupangApiClient;
import com.pms.service.coupang.CoupangOrderStatus;
import com.pms.service.elevenst.ElevenstRejectedException;
import com.pms.service.elevenst.ElevenstSellerActions;
import com.pms.service.masterstock.MasterUnitStockAdjuster;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * OrderCancelServiceImpl 분류·그룹핑·전송 바디·응답 판정·write-back·이력 테스트 (FEATURE_2609_25).
 *
 * CoupangApiClient·OrderLineRepository·OrderCancelActionRepository·CoupangProperties 는 @Mock,
 * ObjectMapper 는 실제 인스턴스(요청 바디를 문자열로 캡처해 검증하기 위해).
 */
@ExtendWith(MockitoExtension.class)
class OrderCancelServiceImplTest {

    private static final String CANCEL_PATH =
            "/v2/providers/openapi/apis/api/v5/vendors/{vendorId}/orders/{orderId}/cancel";

    @Mock
    private CoupangApiClient coupangApiClient;
    @Mock
    private CoupangProperties coupangProperties;
    @Mock
    private OrderLineRepository orderLineRepository;
    @Mock
    private CoupangOrderLineRepository coupangOrderLineRepository;
    @Mock
    private OrderCancelActionRepository orderCancelActionRepository;
    @Mock
    private ElevenstSellerActions elevenstSellerActions;
    @Mock
    private ElevenstOrderLineRepository elevenstOrderLineRepository;
    @Mock
    private MasterUnitStockAdjuster masterUnitStockAdjuster;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private OrderCancelServiceImpl service;

    @BeforeEach
    void setUp() {
        // FEATURE_2610_23 / D21: the real adapters over the same mocks.
        service = new OrderCancelServiceImpl(orderLineRepository, List.of(
                new CoupangOrderCancelAdapter(coupangApiClient, coupangProperties, orderLineRepository,
                        coupangOrderLineRepository, orderCancelActionRepository, objectMapper,
                        masterUnitStockAdjuster),
                new ElevenstOrderCancelAdapter(elevenstSellerActions, elevenstOrderLineRepository,
                        orderCancelActionRepository)));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void cancelSendsVendorItemIdsAndReceiptCountsPaired() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001", "wing-user");
        givenLines(
                line(11L, account, "700001", "300001", "5001", OrderStatus.PAID, 3, 0, 0),
                line(12L, account, "700001", "300001", "5002", OrderStatus.PAID, 1, 0, 0));
        given(coupangProperties.getOrderCancelPath()).willReturn(CANCEL_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any()))
                .willReturn(success("CANCEL", "5001", "5002"));

        service.cancel(request(OrderCancelReason.OUT_OF_STOCK, line(11L, 2), line(12L, 1)));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient).post(anyString(), body.capture(), eq(account));
        JsonNode sent = objectMapper.readTree(body.getValue());
        assertThat(sent.get("orderId").asLong()).isEqualTo(300001L);
        // 두 배열의 길이·순서 일치가 API 계약이다.
        assertThat(sent.get("vendorItemIds")).hasSize(2);
        assertThat(sent.get("vendorItemIds").get(0).asLong()).isEqualTo(5001L);
        assertThat(sent.get("vendorItemIds").get(1).asLong()).isEqualTo(5002L);
        assertThat(sent.get("receiptCounts")).hasSize(2);
        assertThat(sent.get("receiptCounts").get(0).asInt()).isEqualTo(2);
        assertThat(sent.get("receiptCounts").get(1).asInt()).isEqualTo(1);
        assertThat(sent.get("bigCancelCode").asText()).isEqualTo("CANERR");
        assertThat(sent.get("middleCancelCode").asText()).isEqualTo("CCTTER");
        assertThat(sent.get("userId").asText()).isEqualTo("wing-user");
    }

    @Test
    void cancelSplitsRequestPerShipmentBox() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001", "wing-user");
        givenLines(
                line(11L, account, "700001", "300001", "5001", OrderStatus.PAID, 1, 0, 0),
                line(12L, account, "700002", "300001", "5002", OrderStatus.PAID, 1, 0, 0));
        given(coupangProperties.getOrderCancelPath()).willReturn(CANCEL_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any()))
                .willReturn(success("CANCEL", "5001"), success("CANCEL", "5002"));

        service.cancel(request(OrderCancelReason.OUT_OF_STOCK, line(11L, 1), line(12L, 1)));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient, times(2)).post(anyString(), body.capture(), any());
        JsonNode first = objectMapper.readTree(body.getAllValues().get(0)).get("vendorItemIds");
        JsonNode second = objectMapper.readTree(body.getAllValues().get(1)).get("vendorItemIds");
        assertThat(first).hasSize(1);
        assertThat(first.get(0).asLong()).isEqualTo(5001L);
        assertThat(second).hasSize(1);
        assertThat(second.get(0).asLong()).isEqualTo(5002L);
    }

    @Test
    void cancelSkipsNonCancellableAndFullyCancelledLines() {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001", "wing-user");
        givenLines(
                line(11L, account, "700001", "300001", "5001", OrderStatus.SHIPPED, 1, 0, 0),
                line(12L, account, "700001", "300001", "5002", OrderStatus.PAID, 2, 2, 0));

        OrderCancelResult result = service.cancel(
                request(OrderCancelReason.OUT_OF_STOCK, line(11L, 1), line(12L, 1)));

        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
        assertThat(result.skipped()).hasSize(2);
        assertThat(result.skipped()).extracting(OrderCancelResult.SkippedLine::orderItemId)
                .containsExactly(11L, 12L);
        assertThat(result.skipped().get(0).reason()).isEqualTo("취소할 수 없는 상태입니다");
        assertThat(result.skipped().get(1).reason()).isEqualTo("이미 전량 취소된 주문입니다");
    }

    @Test
    void cancelMarksNonCoupangLineUnsupported() {
        MarketplaceAccount naver = account(2L, Platform.NAVER, "N001", "wing-user");
        MarketplaceAccount coupang = account(1L, Platform.COUPANG, "A001", "wing-user");
        givenLines(
                line(11L, naver, "700001", "300001", "5001", OrderStatus.PAID, 1, 0, 0),
                line(12L, coupang, null, "300002", "5002", OrderStatus.PAID, 1, 0, 0));

        OrderCancelResult result = service.cancel(
                request(OrderCancelReason.OUT_OF_STOCK, line(11L, 1), line(12L, 1)));

        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
        assertThat(result.unsupported()).extracting(OrderCancelResult.SkippedLine::orderItemId)
                .containsExactly(11L, 12L);
        assertThat(result.unsupported().get(0).reason())
                .isEqualTo("쿠팡 · 11번가 · 롯데ON 주문이 아니거나 배송번호가 없습니다");
    }

    @Test
    void cancelRejectsInvalidRequestBeforeSending() {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001", "wing-user");
        givenLines(
                line(11L, account, "700001", "300001", "5001", OrderStatus.PAID, 3, 1, 0));

        // 취소 가능 수량(3 − 1 = 2) 초과 → 전체 요청을 400 으로 막는다(부분 전송 금지)
        assertThatThrownBy(() -> service.cancel(request(OrderCancelReason.OUT_OF_STOCK, line(11L, 3))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("취소 가능 수량");

        // 같은 라인 중복 → 조용히 합치지 않는다
        assertThatThrownBy(() -> service.cancel(
                request(OrderCancelReason.OUT_OF_STOCK, line(11L, 1), line(11L, 1))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("중복");

        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
    }

    @Test
    void cancelFailsLineWithoutWingId() {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001", null);
        givenLines(
                line(11L, account, "700001", "300001", "5001", OrderStatus.PAID, 1, 0, 0));

        OrderCancelResult result = service.cancel(request(OrderCancelReason.OUT_OF_STOCK, line(11L, 1)));

        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
        assertThat(result.failed()).hasSize(1);
        assertThat(result.failed().get(0).code()).isEqualTo("NO_WING_ID");
        assertThat(result.failed().get(0).orderItemId()).isEqualTo(11L);
    }

    @Test
    void cancelMarksFailedVendorItemIdsAsFailed() {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001", "wing-user");
        givenLines(
                line(11L, account, "700001", "300001", "5001", OrderStatus.PAID, 1, 0, 0),
                line(12L, account, "700001", "300001", "5002", OrderStatus.PAID, 1, 0, 0));
        given(coupangProperties.getOrderCancelPath()).willReturn(CANCEL_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(
                "{\"code\":200,\"message\":\"취소 가능한 개수보다 요청한 개수가 더 많습니다\",\"data\":{"
                        + "\"failedVendorItemIds\":[\"5001\"],"
                        + "\"receiptMap\":{\"90001\":{\"receiptId\":\"90001\",\"receiptType\":\"CANCEL\","
                        + "\"vendorItemIds\":[\"5002\"],\"totalCount\":1}}}}");

        OrderCancelResult result = service.cancel(
                request(OrderCancelReason.OUT_OF_STOCK, line(11L, 1), line(12L, 1)));

        assertThat(result.failed()).hasSize(1);
        assertThat(result.failed().get(0).orderItemId()).isEqualTo(11L);
        assertThat(result.failed().get(0).message())
                .isEqualTo("취소 가능한 개수보다 요청한 개수가 더 많습니다");
        assertThat(result.cancelled()).hasSize(1);
        assertThat(result.cancelled().get(0).orderItemId()).isEqualTo(12L);
        assertThat(result.succeededLines()).isEqualTo(1);
    }

    @Test
    void cancelFailsGroupWhenResponseHasNoData() {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001", "wing-user");
        givenLines(
                line(11L, account, "700001", "300001", "5001", OrderStatus.PAID, 1, 0, 0),
                line(12L, account, "700001", "300001", "5002", OrderStatus.PAID, 1, 0, 0));
        given(coupangProperties.getOrderCancelPath()).willReturn(CANCEL_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn("{\"code\":200}");

        OrderCancelResult result = service.cancel(
                request(OrderCancelReason.OUT_OF_STOCK, line(11L, 1), line(12L, 1)));

        // 스키마가 다르면 조용한 성공이 아니라 시끄러운 실패다.
        assertThat(result.cancelled()).isEmpty();
        assertThat(result.failed()).hasSize(2);
        assertThat(result.failed().get(0).code()).isEqualTo("ERROR");
        verify(orderLineRepository, never()).saveAll(anyList());
    }

    @Test
    void cancelWritesBackByReceiptType() {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001", "wing-user");
        givenLines(
                line(11L, account, "700001", "300001", "5001", OrderStatus.PAID, 2, 0, 0),
                line(12L, account, "700001", "300001", "5002", OrderStatus.PREPARING, 3, 0, 0));
        given(coupangProperties.getOrderCancelPath()).willReturn(CANCEL_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(
                "{\"code\":200,\"data\":{\"failedVendorItemIds\":[],\"receiptMap\":{"
                        + "\"90001\":{\"receiptId\":\"90001\",\"receiptType\":\"CANCEL\","
                        + "\"vendorItemIds\":[\"5001\"],\"totalCount\":2},"
                        + "\"90002\":{\"receiptId\":\"90002\",\"receiptType\":\"STOP_SHIPMENT\","
                        + "\"vendorItemIds\":[\"5002\"],\"totalCount\":1}}}}");

        OrderCancelResult result = service.cancel(
                request(OrderCancelReason.OUT_OF_STOCK, line(11L, 2), line(12L, 1)));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<OrderLine>> captor = ArgumentCaptor.forClass(List.class);
        verify(orderLineRepository).saveAll(captor.capture());
        List<OrderLine> saved = captor.getValue();
        assertThat(saved).hasSize(2);
        // CANCEL → cancelCount, STOP_SHIPMENT → holdCount, status 는 둘 다 불변
        assertThat(saved.get(0).getCancelQty()).isEqualTo(2);
        assertThat(saved.get(0).getHoldQty()).isZero();
        assertThat(saved.get(0).getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(saved.get(1).getCancelQty()).isZero();
        assertThat(saved.get(1).getHoldQty()).isEqualTo(1);
        assertThat(saved.get(1).getStatus()).isEqualTo(OrderStatus.PREPARING);

        // 응답은 어느 컬럼이 늘었든 두 수량을 모두 담는다(D14)
        OrderCancelResult.CancelledLine cancelledFirst = result.cancelled().get(0);
        assertThat(cancelledFirst.resultCancelCount()).isEqualTo(2);
        assertThat(cancelledFirst.resultHoldCount()).isZero();
        assertThat(cancelledFirst.resultPurchasableQty()).isZero();
        assertThat(cancelledFirst.resultStatus()).isEqualTo("CANCELLED");
        assertThat(cancelledFirst.receiptType()).isEqualTo("CANCEL");

        OrderCancelResult.CancelledLine cancelledSecond = result.cancelled().get(1);
        assertThat(cancelledSecond.resultCancelCount()).isZero();
        assertThat(cancelledSecond.resultHoldCount()).isEqualTo(1);
        assertThat(cancelledSecond.resultPurchasableQty()).isEqualTo(2);
        // 결과 상태도 중립 값이다(2609_26 D4) — 원문(INSTRUCT)이 아니다.
        assertThat(cancelledSecond.resultStatus()).isEqualTo("PREPARING");
        assertThat(result.succeededQty()).isEqualTo(3);
    }

    @Test
    void testConfirmedCancelReportsCancelChange() {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001", "wing-user");
        givenLines(line(7L, account, "700001", "300001", "5001", OrderStatus.PAID, 2, 0, 0));
        given(coupangProperties.getOrderCancelPath()).willReturn(CANCEL_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(success("CANCEL", "5001"));

        service.cancel(request(OrderCancelReason.OUT_OF_STOCK, line(7L, 1)));

        verify(masterUnitStockAdjuster).onCancelQtyChanged(7L, OrderStatus.PAID, 0, 1);
    }

    @Test
    void cancelKeepsSuccessWhenWriteBackFails() {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001", "wing-user");
        givenLines(
                line(11L, account, "700001", "300001", "5001", OrderStatus.PAID, 1, 0, 0));
        given(coupangProperties.getOrderCancelPath()).willReturn(CANCEL_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any()))
                .willReturn(success("CANCEL", "5001"));
        willThrow(new RuntimeException("db down")).given(orderLineRepository).saveAll(anyList());

        OrderCancelResult result = service.cancel(request(OrderCancelReason.OUT_OF_STOCK, line(11L, 1)));

        assertThat(result.succeededLines()).isEqualTo(1);
        assertThat(result.failed()).isEmpty();
    }

    @Test
    void cancelRecordsHistoryForSuccessAndFailure() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("admin@oclyx.com", "n/a", List.of()));
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001", "wing-user");
        givenLines(
                line(11L, account, "700001", "300001", "5001", OrderStatus.PAID, 1, 0, 0),
                line(12L, account, "700001", "300001", "5002", OrderStatus.PAID, 1, 0, 0),
                line(13L, account, "700001", "300001", "5003", OrderStatus.SHIPPED, 1, 0, 0));
        given(coupangProperties.getOrderCancelPath()).willReturn(CANCEL_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(
                "{\"code\":200,\"message\":\"OK\",\"data\":{\"failedVendorItemIds\":[\"5002\"],"
                        + "\"receiptMap\":{\"90001\":{\"receiptId\":\"90001\",\"receiptType\":\"CANCEL\","
                        + "\"vendorItemIds\":[\"5001\"],\"totalCount\":1}}}}");

        service.cancel(request(OrderCancelReason.WRONG_PRICE,
                line(11L, 1), line(12L, 1), line(13L, 1)));

        ArgumentCaptor<OrderCancelAction> captor = ArgumentCaptor.forClass(OrderCancelAction.class);
        // 스킵된 라인(13)은 사용자가 고른 것이 아니라 서버가 걸러낸 건이라 이력에 남기지 않는다.
        verify(orderCancelActionRepository, times(2)).save(captor.capture());
        List<OrderCancelAction> rows = captor.getAllValues();
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.getReason()).isEqualTo(OrderCancelReason.WRONG_PRICE);
            assertThat(row.getPlatformReasonCode()).isEqualTo("CCPRER");
            assertThat(row.getReasonText()).isNull();
            assertThat(row.getCreatedBy()).isEqualTo("admin@oclyx.com");
            // 🔴 이력의 status_at_send 는 플랫폼 원문이다(PLAN D1) — 중립 이름을 넣으면 한 컬럼에 두 어휘가 섞인다.
            assertThat(row.getStatusAtSend()).isEqualTo("ACCEPT");
        });
        assertThat(rows.get(0).isSucceeded()).isTrue();
        assertThat(rows.get(0).getReceiptType()).isEqualTo("CANCEL");
        assertThat(rows.get(0).getReceiptId()).isEqualTo("90001");
        assertThat(rows.get(1).isSucceeded()).isFalse();
        assertThat(rows.get(1).getReceiptType()).isNull();
    }

    // ---- FEATURE_2610_17 / D61: 11st sale refusal ----

    @Test
    void elevenstLine_goesTo1638AsAWholeLine_andIsReportedWithZeroQuantity() {
        MarketplaceAccount eleven = MarketplaceAccountFixture.elevenstStubBuilder("KEY").id(9L).build();
        OrderLine line = line(21L, eleven, "D1", "O1", "P1", OrderStatus.PAID, 3, 0, 0);
        ElevenstOrderLine mirror = ElevenstOrderLine.builder().orderLine(line).ordNo("O1").ordPrdSeq("1").build();
        given(orderLineRepository.findWithAccountByIdIn(any())).willReturn(List.of(line));
        given(elevenstOrderLineRepository.findByOrderLine_IdIn(List.of(21L))).willReturn(List.of(mirror));
        given(elevenstSellerActions.rejectOrder(eleven, mirror, "08", "전 옵션 품절"))
                .willReturn(new ElevenstSellerActions.Outcome("0", "정상 처리"));

        OrderCancelResult result = service.cancel(new OrderCancelRequest(List.of(line(21L, 1)), null, "08",
                " 전 옵션 품절 "));

        verify(elevenstSellerActions).rejectOrder(eleven, mirror, "08", "전 옵션 품절");
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
        assertThat(result.cancelled()).extracting(OrderCancelResult.CancelledLine::cancelledQty,
                OrderCancelResult.CancelledLine::receiptType)
                .containsExactly(tuple(0, "ELEVENST_SALE_REFUSAL"));
    }

    @Test
    void elevenstLine_withAReasonCodeOutsideTheList_is400_andNothingIsSent_D71() {
        MarketplaceAccount eleven = MarketplaceAccountFixture.elevenstStubBuilder("KEY").id(9L).build();
        OrderLine line = line(21L, eleven, "D1", "O1", "P1", OrderStatus.PREPARING, 1, 0, 0);
        given(orderLineRepository.findWithAccountByIdIn(any())).willReturn(List.of(line));

        assertThatThrownBy(() -> service.cancel(new OrderCancelRequest(List.of(line(21L, 1)),
                OrderCancelReason.OUT_OF_STOCK, "05", "품절")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("취소 사유를 선택하세요");
        verify(elevenstSellerActions, never()).rejectOrder(any(), any(), any(), any());
        verify(orderCancelActionRepository, never()).save(any());
    }

    @Test
    void coupangLine_withoutReason_is400_andNothingIsSent_D71() {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001", "wing-user");
        OrderLine line = line(11L, account, "700001", "300001", "5001", OrderStatus.PAID, 1, 0, 0);
        given(orderLineRepository.findWithAccountByIdIn(any())).willReturn(List.of(line));

        assertThatThrownBy(() -> service.cancel(request(null, line(11L, 1))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("취소 사유를 선택하세요");
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
        verify(orderCancelActionRepository, never()).save(any());
    }

    @Test
    void elevenstSaleRefusal_successAndFailure_eachLeaveOneHistoryRow_D70() {
        MarketplaceAccount eleven = MarketplaceAccountFixture.elevenstStubBuilder("KEY").id(9L).build();
        OrderLine ok = line(21L, eleven, "D1", "O1", "P1", OrderStatus.PAID, 3, 1, 0);
        OrderLine refused = line(22L, eleven, "D2", "O2", "P2", OrderStatus.PAID, 1, 0, 0);
        ElevenstOrderLine okMirror = ElevenstOrderLine.builder().orderLine(ok).ordNo("O1").ordPrdSeq("1")
                .platformStatus("202").build();
        ElevenstOrderLine refusedMirror = ElevenstOrderLine.builder().orderLine(refused).ordNo("O2").ordPrdSeq("1")
                .platformStatus("201").build();
        given(orderLineRepository.findWithAccountByIdIn(any())).willReturn(List.of(ok, refused));
        given(elevenstOrderLineRepository.findByOrderLine_IdIn(List.of(21L, 22L)))
                .willReturn(List.of(okMirror, refusedMirror));
        given(elevenstSellerActions.rejectOrder(eleven, okMirror, "08", "품절"))
                .willReturn(new ElevenstSellerActions.Outcome("0", "정상 처리"));
        willThrow(new ElevenstRejectedException("거절 (-21004)", "-21004", "거절"))
                .given(elevenstSellerActions).rejectOrder(eleven, refusedMirror, "08", "품절");

        service.cancel(new OrderCancelRequest(List.of(line(21L, 1), line(22L, 1)), null, "08", "품절"));

        ArgumentCaptor<OrderCancelAction> captor = ArgumentCaptor.forClass(OrderCancelAction.class);
        verify(orderCancelActionRepository, times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(OrderCancelAction::getReason,
                        OrderCancelAction::getPlatformReasonCode, OrderCancelAction::getReasonText,
                        OrderCancelAction::getQuantity, OrderCancelAction::getStatusAtSend,
                        OrderCancelAction::isSucceeded, OrderCancelAction::getReceiptType,
                        OrderCancelAction::getResultCode, OrderCancelAction::getResultMessage)
                .containsExactly(
                        tuple(null, "08", "품절", 2, "202", true, "ELEVENST_SALE_REFUSAL", "0", "정상 처리"),
                        tuple(null, "08", "품절", 1, "201", false, "ELEVENST_SALE_REFUSAL", "-21004", "거절"));
    }

    // ── 헬퍼 ──────────────────────────────────────────────────────────────

    private OrderCancelRequest request(OrderCancelReason reason, OrderCancelRequest.Line... lines) {
        return new OrderCancelRequest(List.of(lines), reason);
    }

    private OrderCancelRequest.Line line(Long orderItemId, int quantity) {
        return new OrderCancelRequest.Line(orderItemId, quantity);
    }

    private MarketplaceAccount account(Long id, Platform platform, String vendorId, String vendorUserId) {
        Seller seller = Seller.builder().id(id).sellerName("셀러" + id)
                .businessRegistration("123-45-6789" + id).build();
        return MarketplaceAccountFixture.coupangStubBuilder(vendorId, vendorUserId)
                .id(id).seller(seller).platform(platform)
                .isActive(true).build();
    }

    /** 라인 id → 쿠팡 거울. {@link #line} 이 채우고 {@link #givenLines} 가 스텁으로 세운다. */
    private final Map<Long, CoupangOrderLine> mirrors = new LinkedHashMap<>();

    /**
     * core 라인 1건 + 그 쿠팡 거울을 만든다.
     *
     * <p>전송 식별자(vendorItemId)와 이력의 근거(platform_status)는 거울 쪽 값이다(2609_26 / 04 §3-3).
     */
    private OrderLine line(Long id, MarketplaceAccount account, String boxId, String orderId,
                           String itemId, OrderStatus status, int orderQty, int cancelQty, int holdQty) {
        Order order = Order.builder()
                .id(1000L + id).marketplaceAccount(account).platform(account.getPlatform())
                .externalOrderId(orderId).build();
        OrderShipment shipment = (boxId == null) ? null
                : OrderShipment.builder().order(order).externalShipmentId(boxId).build();
        OrderLine line = OrderLine.builder()
                .id(id).order(order).orderShipment(shipment)
                .orderQty(orderQty).cancelQty(cancelQty).holdQty(holdQty)
                .status(status).build();
        mirrors.put(id, CoupangOrderLine.builder()
                .id(2000L + id).orderLine(line).marketplaceAccount(account)
                .shipmentBoxId(boxId).orderIdRaw(orderId).vendorItemId(itemId)
                .platformStatus(CoupangOrderStatus.forOrderStatus(status).get(0).name())
                .build());
        return line;
    }

    /** 조회 스텁 — core 라인과 거울을 한 벌로 세운다. */
    private void givenLines(OrderLine... lines) {
        List<OrderLine> list = List.of(lines);
        given(orderLineRepository.findWithAccountByIdIn(any())).willReturn(list);
        given(coupangOrderLineRepository.findByOrderLine_IdIn(anyList()))
                .willReturn(list.stream().map(l -> mirrors.get(l.getId())).toList());
    }

    /** 전량 성공 응답 — 하나의 접수에 vendorItemId 들이 묶인 모양. */
    private String success(String receiptType, String... vendorItemIds) {
        StringBuilder ids = new StringBuilder();
        for (int i = 0; i < vendorItemIds.length; i++) {
            if (i > 0) ids.append(",");
            ids.append("\"").append(vendorItemIds[i]).append("\"");
        }
        return "{\"code\":200,\"message\":\"OK\",\"data\":{\"failedVendorItemIds\":[],\"receiptMap\":{"
                + "\"90001\":{\"receiptId\":\"90001\",\"receiptType\":\"" + receiptType + "\","
                + "\"vendorItemIds\":[" + ids + "],\"totalCount\":" + vendorItemIds.length + "}}}}";
    }
}
