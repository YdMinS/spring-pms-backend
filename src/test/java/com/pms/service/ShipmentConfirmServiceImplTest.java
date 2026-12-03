package com.pms.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pms.config.CoupangProperties;
import com.pms.domain.CoupangOrderLine;
import com.pms.domain.InternalShipmentStage;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.Order;
import com.pms.domain.OrderLine;
import com.pms.domain.OrderShipment;
import com.pms.domain.OrderStatus;
import com.pms.domain.Platform;
import com.pms.domain.Seller;
import com.pms.domain.ShipmentParcel;
import com.pms.dto.request.ManualShipmentRequest;
import com.pms.fixture.MarketplaceAccountFixture;
import com.pms.repository.CoupangOrderLineRepository;
import com.pms.repository.MarketplaceAccountRepository;
import com.pms.repository.OrderLineRepository;
import com.pms.repository.OrderShipmentRepository;
import com.pms.repository.ShipmentParcelRepository;
import com.pms.service.coupang.CoupangApiClient;
import com.pms.service.coupang.OrderUpserter;
import com.pms.service.elevenst.ElevenstOrderActions;
import com.pms.service.reservation.InternalShipmentStageService;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.client.RestClientException;

import java.io.ByteArrayOutputStream;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * ShipmentConfirmServiceImpl 전개·그룹핑·응답집계 테스트.
 *
 * CoupangApiClient·OrderLineRepository·CarrierCodeService·CoupangProperties 는 @Mock,
 * ObjectMapper 는 실제 인스턴스(요청 바디 직렬화/응답 파싱을 실제로 검증).
 */
@ExtendWith(MockitoExtension.class)
class ShipmentConfirmServiceImplTest {

    private static final String INVOICES_PATH =
            "/v2/providers/openapi/apis/api/v4/vendors/{vendorId}/orders/invoices";
    private static final String UPDATE_INVOICES_PATH =
            "/v2/providers/openapi/apis/api/v4/vendors/{vendorId}/orders/updateInvoices";
    private static final String ORDER_BY_ID_PATH =
            "/v2/providers/openapi/apis/api/v4/vendors/{vendorId}/{orderId}/ordersheets";

    @Mock
    private CoupangApiClient coupangApiClient;
    @Mock
    private OrderLineRepository orderLineRepository;
    @Mock
    private CoupangOrderLineRepository coupangOrderLineRepository;
    @Mock
    private CarrierCodeService carrierCodeService;
    @Mock
    private CoupangProperties coupangProperties;
    @Mock
    private MarketplaceAccountRepository marketplaceAccountRepository;
    @Mock
    private OrderUpserter orderUpserter;
    @Mock
    private ShipmentParcelRecorder shipmentParcelRecorder;
    @Mock
    private OrderAcknowledgeService orderAcknowledgeService;
    @Mock
    private InternalShipmentStageService internalShipmentStageService;
    @Mock
    private ElevenstOrderActions elevenstOrderActions;
    @Mock
    private ElevenstManualShipper elevenstManualShipper;
    @Mock
    private OrderShipmentRepository orderShipmentRepository;
    @Mock
    private ShipmentParcelRepository shipmentParcelRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ShipmentConfirmServiceImpl service;

    /** 라인 id → 쿠팡 거울. {@link #line} 이 채우고 아래 스텁이 배치 조회를 흉내낸다. */
    private final Map<Long, CoupangOrderLine> mirrors = new LinkedHashMap<>();

    @BeforeEach
    void setUp() {
        // FEATURE_2610_23 / D21 · D23: the real adapters over the same mocks; Coupang opens the internal stage.
        InvoiceWriteBack writeBack = new InvoiceWriteBack(orderLineRepository, shipmentParcelRecorder, carrierCodeService,
                orderShipmentRepository, shipmentParcelRepository);
        service = new ShipmentConfirmServiceImpl(orderLineRepository, carrierCodeService, orderAcknowledgeService,
                internalShipmentStageService, writeBack,
                new InternalStageMarkets(List.of(new CoupangOrderAcknowledgeAdapter(null, null, null, null))),
                List.of(new CoupangShipmentInvoiceAdapter(coupangApiClient, coupangProperties, orderLineRepository,
                                coupangOrderLineRepository, marketplaceAccountRepository, carrierCodeService,
                                objectMapper, orderUpserter, shipmentParcelRecorder, writeBack),
                        new ElevenstShipmentInvoiceAdapter(orderLineRepository, carrierCodeService,
                                shipmentParcelRecorder, elevenstOrderActions, elevenstManualShipper, writeBack)));
        // vendorItemId 는 core 가 아니라 쿠팡 거울에 있다(2609_26 / 04 §3-3) — 배치 조회를 그대로 흉내낸다.
        lenient().when(coupangOrderLineRepository.findByOrderLine_IdIn(anyList()))
                .thenAnswer(invocation -> {
                    List<?> ids = invocation.getArgument(0);
                    return ids.stream().map(mirrors::get).filter(Objects::nonNull).toList();
                });
    }

    @Test
    void confirm_happy_합포장전개() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine l1 = line(account, "302012345678", "4000019469460", "3823839899");
        OrderLine l2 = line(account, "302012345678", "4000019469460", "3823839900");
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(l1, l2));
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302012345678", "302012345678"));

        // 주문번호는 숫자셀(지수표기 파싱 검증), 운송장번호는 문자열.
        MockMultipartFile file = xlsx(new Object[][]{{4000019469460L, "123456789"}});

        ShipmentConfirmResult result = service.confirm(file);

        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient).post(anyString(), bodyCaptor.capture(), eq(account));
        JsonNode dtos = objectMapper.readTree(bodyCaptor.getValue()).get("orderSheetInvoiceApplyDtos");
        assertThat(dtos).hasSize(2);
        // 합포장: shipmentBoxId·invoiceNumber 동일, vendorItemId 상이.
        assertThat(dtos.get(0).get("vendorItemId").asLong()).isNotEqualTo(dtos.get(1).get("vendorItemId").asLong());
        assertThat(dtos.get(0).get("shipmentBoxId").asLong()).isEqualTo(dtos.get(1).get("shipmentBoxId").asLong());
        assertThat(dtos.get(0).get("invoiceNumber").asText()).isEqualTo("123456789");
        assertThat(dtos.get(1).get("invoiceNumber").asText()).isEqualTo("123456789");
        assertThat(dtos.get(0).get("splitShipping").asBoolean()).isFalse();
        assertThat(dtos.get(0).get("deliveryCompanyCode").asText()).isEqualTo("CJGLS");

        assertThat(result.succeeded()).isEqualTo(2);
        assertThat(result.unmatched()).isEmpty();
        assertThat(result.matchedOrders()).isEqualTo(1);
    }

    @Test
    void confirm_미매칭() throws Exception {
        given(orderLineRepository.findByExternalOrderId("9999")).willReturn(List.of());

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"9999", "123"}}));

        assertThat(result.unmatched()).containsExactly("9999");
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
    }

    @Test
    void confirm_계정별그룹핑() throws Exception {
        MarketplaceAccount account1 = account(1L, Platform.COUPANG, "A001");
        MarketplaceAccount account2 = account(2L, Platform.COUPANG, "B002");
        given(orderLineRepository.findByExternalOrderId("1001")).willReturn(List.of(line(account1, "9001", "1001", "8001")));
        given(orderLineRepository.findByExternalOrderId("1002")).willReturn(List.of(line(account1, "9002", "1002", "8002")));
        given(orderLineRepository.findByExternalOrderId("1003")).willReturn(List.of(line(account2, "9003", "1003", "8003")));
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("9001"));

        service.confirm(xlsx(new Object[][]{{"1001", "i1"}, {"1002", "i2"}, {"1003", "i3"}}));

        ArgumentCaptor<String> pathCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        // 판매자별 분리: 계정 2개 → POST 2회 (같은 계정 다주문은 1 POST 로 합산).
        verify(coupangApiClient, times(2)).post(pathCaptor.capture(), bodyCaptor.capture(), any());
        // 계정별 path(vendorId 치환) 상이.
        assertThat(pathCaptor.getAllValues()).anySatisfy(p -> assertThat(p).contains("A001"));
        assertThat(pathCaptor.getAllValues()).anySatisfy(p -> assertThat(p).contains("B002"));
        // account1 배치에 A·B 라인 합산(2 dto), account2 는 1 dto.
        List<Integer> dtoSizes = bodyCaptor.getAllValues().stream()
                .map(this::dtoCount).sorted().toList();
        assertThat(dtoSizes).containsExactly(1, 2);
    }

    @Test
    void confirm_비쿠팡_배제() throws Exception {
        MarketplaceAccount naver = account(1L, Platform.NAVER, "N001");
        given(orderLineRepository.findByExternalOrderId("4000")).willReturn(List.of(line(naver, "302", "4000", "3823")));

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"4000", "123"}}));

        assertThat(result.unmatched()).contains("4000");
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
        // 플랫폼 가드 잠금: resolve 도 미호출.
        verify(carrierCodeService, never()).resolveDeliveryCompanyCode(any());
        // 비-COUPANG 은 폴백 대상이 아니다 — 네이버 주문을 쿠팡에 조회하면 안 된다.
        verify(coupangApiClient, never()).get(anyString(), anyString(), any());
    }

    @Test
    void confirm_부분실패() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        given(orderLineRepository.findByExternalOrderId("4000")).willReturn(List.of(line(account, "302", "4000", "5001")));
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responsePartialFail());

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"4000", "123"}}));

        assertThat(result.failed()).hasSize(1);
        assertThat(result.failed().get(0).shipmentBoxId()).isEqualTo("302");
        assertThat(result.failed().get(0).resultCode()).isEqualTo("DUPLICATE_INVOICE_NUMBER");
        assertThat(result.succeeded()).isZero();
    }

    @Test
    void confirm_공백행스킵() throws Exception {
        // 유효행 1 + 운송장번호 공백행 1 → totalRows 는 1 (공백행 제외).
        given(orderLineRepository.findByExternalOrderId("4000")).willReturn(List.of());

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"4000", "123"}, {"5000", ""}}));

        assertThat(result.totalRows()).isEqualTo(1);
    }

    // --- 폴백 (PLAN D16): DB 미매칭 주문을 쿠팡 단건 조회로 확정 ---

    @Test
    void confirm_DB미매칭이면_쿠팡단건조회로_폴백해_송장업로드() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of());
        given(marketplaceAccountRepository.findByIsActiveTrue()).willReturn(List.of(account));
        given(coupangProperties.getOrdersheetByOrderPath()).willReturn(ORDER_BY_ID_PATH);
        given(coupangApiClient.get(anyString(), anyString(), any()))
                .willReturn(singleOrderTwoLines());
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any()))
                .willReturn(responseAllSuccess("302012345678", "302012345678"));

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{4000019469460L, "123456789"}}));

        // 조회 경로에 vendorId·orderId 가 치환된다.
        ArgumentCaptor<String> getPath = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient).get(getPath.capture(), eq(""), eq(account));
        assertThat(getPath.getValue()).contains("A001").contains("4000019469460");

        // 합포장 전량 전송: 박스의 vendorItemId 2개가 모두 dto 로 나간다.
        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient).post(anyString(), bodyCaptor.capture(), eq(account));
        JsonNode dtos = objectMapper.readTree(bodyCaptor.getValue()).get("orderSheetInvoiceApplyDtos");
        assertThat(dtos).hasSize(2);
        assertThat(List.of(dtos.get(0).get("vendorItemId").asLong(), dtos.get(1).get("vendorItemId").asLong()))
                .containsExactlyInAnyOrder(3823839899L, 3823839900L);
        assertThat(dtos.get(0).get("invoiceNumber").asText()).isEqualTo("123456789");

        assertThat(result.unmatched()).isEmpty();
        assertThat(result.matchedOrders()).isEqualTo(1);
    }

    @Test
    void confirm_폴백조회도실패하면_미매칭유지하고_POST안함() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        given(orderLineRepository.findByExternalOrderId("4000")).willReturn(List.of());
        given(marketplaceAccountRepository.findByIsActiveTrue()).willReturn(List.of(account));
        given(coupangProperties.getOrdersheetByOrderPath()).willReturn(ORDER_BY_ID_PATH);
        given(coupangApiClient.get(anyString(), anyString(), any()))
                .willThrow(new RestClientException("504 Gateway Timeout"));

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"4000", "123"}}));

        assertThat(result.unmatched()).containsExactly("4000");
        assertThat(result.matchedOrders()).isZero();
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
    }

    @Test
    void confirm_폴백응답의_전량취소라인은_제외() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        given(orderLineRepository.findByExternalOrderId("4000")).willReturn(List.of());
        given(marketplaceAccountRepository.findByIsActiveTrue()).willReturn(List.of(account));
        given(coupangProperties.getOrdersheetByOrderPath()).willReturn(ORDER_BY_ID_PATH);
        given(coupangApiClient.get(anyString(), anyString(), any()))
                .willReturn(singleOrderOneCancelledLine());
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302"));

        service.confirm(xlsx(new Object[][]{{"4000", "123"}}));

        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient).post(anyString(), bodyCaptor.capture(), any());
        JsonNode dtos = objectMapper.readTree(bodyCaptor.getValue()).get("orderSheetInvoiceApplyDtos");
        assertThat(dtos).hasSize(1);                                   // 전량 취소 라인 제외
        assertThat(dtos.get(0).get("vendorItemId").asLong()).isEqualTo(5002L);
    }

    // --- 상태 필터 (PLAN 2609_07): 이미 발송된 라인 제외 + 성공 박스 write-back ---

    @Test
    void confirm_DEPARTURE라인은_조회없이_스킵() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        given(orderLineRepository.findByExternalOrderId("4000"))
                .willReturn(List.of(line(account, "302", "4000", "5001", OrderStatus.SHIPPED)));

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"4000", "123"}}));

        // 쿠팡 호출 0회: 전송도, 상태 확인 조회도 하지 않는다.
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
        verify(coupangApiClient, never()).get(anyString(), anyString(), any());
        assertThat(result.skipped()).hasSize(1);
        assertThat(result.skipped().get(0).orderId()).isEqualTo("4000");
        // 스킵 상태도 중립 값이다(2609_26 D4) — 원문(DEPARTURE)이 아니다.
        assertThat(result.skipped().get(0).status()).isEqualTo("SHIPPED");
        assertThat(result.matchedOrders()).isZero();
        assertThat(result.unmatched()).isEmpty();
        assertThat(result.failed()).isEmpty();
    }

    @Test
    void confirm_박스별상태혼재시_미발송박스만전송() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        given(orderLineRepository.findByExternalOrderId("4000")).willReturn(List.of(
                line(account, "9001", "4000", "5001", OrderStatus.PREPARING),
                line(account, "9002", "4000", "5002", OrderStatus.SHIPPED)));
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("9001"));

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"4000", "123"}}));

        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient).post(anyString(), bodyCaptor.capture(), any());
        JsonNode dtos = objectMapper.readTree(bodyCaptor.getValue()).get("orderSheetInvoiceApplyDtos");
        assertThat(dtos).hasSize(1);                                   // 미발송 박스만
        assertThat(dtos.get(0).get("shipmentBoxId").asLong()).isEqualTo(9001L);
        // 스킵 박스는 별도 보고하지 않는다(이미 발송된 박스라 알릴 게 없다).
        assertThat(result.skipped()).isEmpty();
        assertThat(result.matchedOrders()).isEqualTo(1);
    }

    @Test
    void confirm_로컬ACCEPT라인도_조회없이_전송() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        given(orderLineRepository.findByExternalOrderId("4000"))
                .willReturn(List.of(line(account, "302", "4000", "5001", OrderStatus.PAID)));
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302"));

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"4000", "123"}}));

        verify(coupangApiClient).post(anyString(), anyString(), any());
        // 승격 조회 없음: 로컬 ACCEPT 는 동기화 지연일 뿐이라 그냥 전송한다.
        verify(coupangApiClient, never()).get(anyString(), anyString(), any());
        assertThat(result.matchedOrders()).isEqualTo(1);
        assertThat(result.skipped()).isEmpty();
    }

    @Test
    void confirm_성공박스는_로컬status를_DEPARTURE로갱신() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        given(orderLineRepository.findByExternalOrderId("4000"))
                .willReturn(List.of(line(account, "9001", "4000", "5001", OrderStatus.PREPARING)));
        given(orderLineRepository.findByExternalOrderId("4001"))
                .willReturn(List.of(line(account, "9002", "4001", "5002", OrderStatus.PREPARING)));
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseMixed());

        ShipmentConfirmResult result = service.confirm(
                xlsx(new Object[][]{{"4000", "i1"}, {"4001", "i2"}}));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<OrderLine>> saved = ArgumentCaptor.forClass(List.class);
        verify(orderLineRepository).saveAll(saved.capture());
        assertThat(saved.getValue()).hasSize(1);                       // 실패 박스는 갱신하지 않는다
        assertThat(saved.getValue().get(0).getOrderShipment().getExternalShipmentId()).isEqualTo("9001");
        assertThat(saved.getValue().get(0).getStatus()).isEqualTo(OrderStatus.SHIPPED);
        assertThat(result.succeeded()).isEqualTo(1);
        assertThat(result.failed()).hasSize(1);
    }

    @Test
    void confirm_로컬갱신실패해도_성공집계유지() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        given(orderLineRepository.findByExternalOrderId("4000"))
                .willReturn(List.of(line(account, "302", "4000", "5001", OrderStatus.PREPARING)));
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302"));
        given(orderLineRepository.saveAll(any())).willThrow(new RuntimeException("db"));

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"4000", "123"}}));

        // 쿠팡 전송은 이미 성공 — 로컬 갱신 실패가 결과를 뒤집으면 사용자가 재업로드(중복 전송)한다.
        assertThat(result.succeeded()).isEqualTo(1);
        assertThat(result.failed()).isEmpty();
    }

    @Test
    void confirm_폴백응답의_발송완료박스는_스킵() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        given(orderLineRepository.findByExternalOrderId("4000")).willReturn(List.of());
        given(marketplaceAccountRepository.findByIsActiveTrue()).willReturn(List.of(account));
        given(coupangProperties.getOrdersheetByOrderPath()).willReturn(ORDER_BY_ID_PATH);
        given(coupangApiClient.get(anyString(), anyString(), any())).willReturn(singleOrderDelivering());

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"4000", "123"}}));

        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
        assertThat(result.skipped()).hasSize(1);
        assertThat(result.skipped().get(0).orderId()).isEqualTo("4000");
        assertThat(result.skipped().get(0).status()).isEqualTo("DELIVERING");
        assertThat(result.unmatched()).isEmpty();
        assertThat(result.matchedOrders()).isZero();
    }

    // --- 적재 단일화 (PLAN 2609_13): 폴백으로 조회한 박스도 order_item 에 남긴다 ---

    @Test
    void 폴백조회분을적재한다() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of());
        given(marketplaceAccountRepository.findByIsActiveTrue()).willReturn(List.of(account));
        given(coupangProperties.getOrdersheetByOrderPath()).willReturn(ORDER_BY_ID_PATH);
        given(coupangApiClient.get(anyString(), anyString(), any())).willReturn(singleOrderTwoLines());
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any()))
                .willReturn(responseAllSuccess("302012345678", "302012345678"));

        service.confirm(xlsx(new Object[][]{{4000019469460L, "123456789"}}));

        // 이미 받아온 응답이라 추가 API 호출 없이 저장된다(PLAN 2609_13 D1).
        verify(orderUpserter).upsertBox(eq(account), any());
    }

    @Test
    void 전송제외박스도적재한다() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        given(orderLineRepository.findByExternalOrderId("4000")).willReturn(List.of());
        given(marketplaceAccountRepository.findByIsActiveTrue()).willReturn(List.of(account));
        given(coupangProperties.getOrdersheetByOrderPath()).willReturn(ORDER_BY_ID_PATH);
        given(coupangApiClient.get(anyString(), anyString(), any())).willReturn(singleOrderDelivering());

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"4000", "123"}}));

        // 배송지시 이상이라 전송에선 빠지지만, 그 상태가 정확한 값이라 저장 가치가 있다(D9).
        verify(orderUpserter).upsertBox(eq(account), any());
        assertThat(result.skipped()).hasSize(1);
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
    }

    @Test
    void 적재실패해도전송은진행된다() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of());
        given(marketplaceAccountRepository.findByIsActiveTrue()).willReturn(List.of(account));
        given(coupangProperties.getOrdersheetByOrderPath()).willReturn(ORDER_BY_ID_PATH);
        given(coupangApiClient.get(anyString(), anyString(), any())).willReturn(singleOrderTwoLines());
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any()))
                .willReturn(responseAllSuccess("302012345678", "302012345678"));
        willThrow(new RuntimeException("boom")).given(orderUpserter).upsertBox(any(), any());

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{4000019469460L, "123456789"}}));

        // 전송이 우선이다(D6) — 저장 실패는 삼키고 송장은 그대로 나간다.
        verify(coupangApiClient).post(anyString(), anyString(), eq(account));
        assertThat(result.succeeded()).isEqualTo(2);
    }

    @Test
    void confirm_폴백_전량취소주문은_스킵아님_미매칭유지() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        given(orderLineRepository.findByExternalOrderId("4000")).willReturn(List.of());
        given(marketplaceAccountRepository.findByIsActiveTrue()).willReturn(List.of(account));
        given(coupangProperties.getOrdersheetByOrderPath()).willReturn(ORDER_BY_ID_PATH);
        given(coupangApiClient.get(anyString(), anyString(), any())).willReturn(singleOrderAllCancelled());

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"4000", "123"}}));

        // 라인이 빈 이유가 상태가 아니라 전량취소 → "이미 발송됨"으로 거짓 보고하면 안 된다.
        assertThat(result.skipped()).isEmpty();
        assertThat(result.unmatched()).containsExactly("4000");
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
    }

    // --- helpers ---

    // ---------- 단건 발송처리(confirmManual, PLAN 2609_11) ----------

    @Test
    void confirmManual_신규모드_박스전체라인전송() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine anchor = line(account, "302012345678", "4000019469460", "8001");
        OrderLine l2 = line(account, "302012345678", "4000019469460", "8002");
        OrderLine l3 = line(account, "302012345678", "4000019469460", "8003");
        given(orderLineRepository.findWithAccountAndSellerById(1L)).willReturn(Optional.of(anchor));
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(anchor, l2, l3));
        given(carrierCodeService.validateDeliveryCompanyCode("CJGLS", Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302012345678"));

        ManualShipmentResult result = service.confirmManual(
                new ManualShipmentRequest(1L, "CJGLS", " 123456789 "));

        ArgumentCaptor<String> pathCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient).post(pathCaptor.capture(), bodyCaptor.capture(), eq(account));
        assertThat(pathCaptor.getValue()).isEqualTo(INVOICES_PATH.replace("{vendorId}", "A001"));

        JsonNode dtos = objectMapper.readTree(bodyCaptor.getValue()).get("orderSheetInvoiceApplyDtos");
        assertThat(dtos).hasSize(3);
        for (JsonNode dto : dtos) {
            assertThat(dto.get("invoiceNumber").asText()).isEqualTo("123456789");   // trim (D15)
            assertThat(dto.get("deliveryCompanyCode").asText()).isEqualTo("CJGLS");
            assertThat(dto.get("shipmentBoxId").asLong()).isEqualTo(302012345678L);
        }
        assertThat(result.mode()).isEqualTo("CREATE");
        assertThat(result.sentLines()).isEqualTo(3);
        assertThat(result.failed()).isEmpty();
    }

    @Test
    void confirmManual_신규모드_성공시_DEPARTURE_writeback() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine anchor = line(account, "302012345678", "4000019469460", "8001");
        OrderLine l2 = line(account, "302012345678", "4000019469460", "8002");
        given(orderLineRepository.findWithAccountAndSellerById(1L)).willReturn(Optional.of(anchor));
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(anchor, l2));
        given(carrierCodeService.validateDeliveryCompanyCode("CJGLS", Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302012345678"));

        ManualShipmentResult result = service.confirmManual(new ManualShipmentRequest(1L, "CJGLS", "123456789"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<OrderLine>> captor = ArgumentCaptor.forClass(List.class);
        verify(orderLineRepository).saveAll(captor.capture());
        assertThat(captor.getValue()).hasSize(2)
                .allMatch(l -> l.getStatus() == OrderStatus.SHIPPED);
        // 클라이언트가 화면 갱신에 그대로 쓰는 값이라 중립 상태여야 한다(2609_26 / 04 Step 4).
        assertThat(result.resultStatus()).isEqualTo("SHIPPED");
        assertThat(result.succeeded()).isEqualTo(1);
    }

    @Test
    void confirmManual_수정모드_updateInvoices경로_writeback없음() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        // 앵커가 이미 배송지시 → 송장수정 모드(D3)
        OrderLine anchor = line(account, "302012345678", "4000019469460", "8001", OrderStatus.SHIPPED);
        given(orderLineRepository.findWithAccountAndSellerById(1L)).willReturn(Optional.of(anchor));
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(anchor));
        given(carrierCodeService.validateDeliveryCompanyCode("CJGLS", Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getUpdateInvoicesPath()).willReturn(UPDATE_INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302012345678"));

        ManualShipmentResult result = service.confirmManual(new ManualShipmentRequest(1L, "CJGLS", "987654321"));

        ArgumentCaptor<String> pathCaptor = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient).post(pathCaptor.capture(), anyString(), eq(account));
        assertThat(pathCaptor.getValue()).isEqualTo(UPDATE_INVOICES_PATH.replace("{vendorId}", "A001"));
        verify(orderLineRepository, never()).saveAll(any());
        assertThat(result.mode()).isEqualTo("UPDATE");
        assertThat(result.resultStatus()).isNull();
    }

    @Test
    void confirmManual_다른박스라인은_제외() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine anchor = line(account, "302012345678", "4000019469460", "8001");
        OrderLine sameBox = line(account, "302012345678", "4000019469460", "8002");
        OrderLine otherBox = line(account, "302012345679", "4000019469460", "8003");
        given(orderLineRepository.findWithAccountAndSellerById(1L)).willReturn(Optional.of(anchor));
        given(orderLineRepository.findByExternalOrderId("4000019469460"))
                .willReturn(List.of(anchor, sameBox, otherBox));
        given(carrierCodeService.validateDeliveryCompanyCode("CJGLS", Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302012345678"));

        ManualShipmentResult result = service.confirmManual(new ManualShipmentRequest(1L, "CJGLS", "123456789"));

        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient).post(anyString(), bodyCaptor.capture(), eq(account));
        JsonNode dtos = objectMapper.readTree(bodyCaptor.getValue()).get("orderSheetInvoiceApplyDtos");
        assertThat(dtos).hasSize(2);
        for (JsonNode dto : dtos) {
            assertThat(dto.get("shipmentBoxId").asLong()).isEqualTo(302012345678L);
        }
        assertThat(result.shipmentBoxId()).isEqualTo("302012345678");
    }

    @Test
    void confirmManual_비쿠팡이면_IllegalArgumentException() {
        MarketplaceAccount account = account(1L, Platform.NAVER, "N001");
        OrderLine anchor = line(account, "302012345678", "4000019469460", "8001");
        given(orderLineRepository.findWithAccountAndSellerById(1L)).willReturn(Optional.of(anchor));

        assertThatThrownBy(() -> service.confirmManual(new ManualShipmentRequest(1L, "CJGLS", "123456789")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("쿠팡");
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
    }

    @Test
    void confirmManual_박스ID없으면_IllegalArgumentException() {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine anchor = line(account, null, "4000019469460", "8001");
        given(orderLineRepository.findWithAccountAndSellerById(1L)).willReturn(Optional.of(anchor));

        assertThatThrownBy(() -> service.confirmManual(new ManualShipmentRequest(1L, "CJGLS", "123456789")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("박스");
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
    }

    @Test
    void confirmManual_택배사코드가_그플랫폼에_없으면_IllegalArgumentException() {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine anchor = line(account, "302012345678", "4000019469460", "8001");
        given(orderLineRepository.findWithAccountAndSellerById(1L)).willReturn(Optional.of(anchor));
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(anchor));
        given(carrierCodeService.validateDeliveryCompanyCode("CJGLS", Platform.COUPANG))
                .willThrow(new IllegalArgumentException("선택한 택배사를 COUPANG 에 사용할 수 없습니다: CJGLS"));

        assertThatThrownBy(() -> service.confirmManual(new ManualShipmentRequest(1L, "CJGLS", "123456789")))
                .isInstanceOf(IllegalArgumentException.class);
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
    }

    @Test
    void confirmManual_쿠팡실패응답이면_failed채우고_writeback없음() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine anchor = line(account, "302", "4000019469460", "8001");
        given(orderLineRepository.findWithAccountAndSellerById(1L)).willReturn(Optional.of(anchor));
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(anchor));
        given(carrierCodeService.validateDeliveryCompanyCode("CJGLS", Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responsePartialFail());

        ManualShipmentResult result = service.confirmManual(new ManualShipmentRequest(1L, "CJGLS", "123456789"));

        assertThat(result.succeeded()).isZero();
        assertThat(result.failed()).hasSize(1);
        assertThat(result.failed().get(0).shipmentBoxId()).isEqualTo("302");
        assertThat(result.failed().get(0).resultCode()).isEqualTo("DUPLICATE_INVOICE_NUMBER");
        assertThat(result.failed().get(0).message()).isEqualTo("중복 송장번호");
        assertThat(result.resultStatus()).isNull();
        verify(orderLineRepository, never()).saveAll(any());
    }

    @Test
    void confirmManual_라인없으면_IllegalArgumentException() {
        given(orderLineRepository.findWithAccountAndSellerById(1L)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.confirmManual(new ManualShipmentRequest(1L, "CJGLS", "123456789")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("주문 라인");
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
    }

    @Test
    void readInvoicesByOrderId_dedupesInFileOrder() throws Exception {
        MockMultipartFile file = xlsx(new Object[][]{
                {"4000019469460", "111"}, {"4000019469460", "111"}, {"4000019469460", "222"}});

        Map<String, List<String>> parsed = service.readInvoicesByOrderId(file);

        assertThat(parsed).containsOnlyKeys("4000019469460");
        assertThat(parsed.get("4000019469460")).containsExactly("111", "222");
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
    }

    @Test
    void sendReservedInvoices_usesStoredCarrierAndRecordsParcelAfterSuccess() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine base = line(account, "302012345678", "4000019469460", "3823839899");
        OrderShipment shipment = base.getOrderShipment().toBuilder().id(55L).build();
        OrderLine l1 = base.toBuilder().orderShipment(shipment).build();   // 같은 id — 거울 행(mirrors)은 base 가 이미 넣었다
        given(orderLineRepository.findWithAccountByOrderShipment_IdIn(any())).willReturn(List.of(l1));
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(l1));
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302012345678"));

        ReservedInvoiceResult result = service.sendReservedInvoices(List.of(
                new ReservedInvoice(55L, "4000019469460", "HANJIN", List.of("111", "222"))));

        assertThat(result.succeededShipmentIds()).containsExactly(55L);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient).post(anyString(), body.capture(), any());
        assertThat(body.getValue()).contains("\"deliveryCompanyCode\":\"HANJIN\"").contains("\"invoiceNumber\":\"111\"");
        verify(carrierCodeService, never()).resolveDeliveryCompanyCode(any());
        verify(shipmentParcelRecorder).recordRepresentative(shipment, "111", "HANJIN", null);
        verify(shipmentParcelRecorder).recordExtras(shipment, List.of("222"), "HANJIN", null);
    }

    @Test
    void confirm_acknowledgesInternalStageOrderBeforeInvoice() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine base = line(account, "302012345678", "4000019469460", "3823839899", OrderStatus.PAID);
        OrderShipment shipment = base.getOrderShipment().toBuilder().id(55L)
                .internalStage(InternalShipmentStage.AWAITING_SHIPMENT).build();
        OrderLine internal = base.toBuilder().orderShipment(shipment).build();
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(internal));
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.COUPANG)).willReturn("CJGLS");
        given(orderAcknowledgeService.acknowledgeForReservation(List.of(3823839899L)))
                .willReturn(new ReservationAckResult(List.of("302012345678"), List.of()));
        given(orderLineRepository.findWithAccountByOrderShipment_IdIn(any())).willReturn(List.of(internal));
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302012345678"));

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"4000019469460", "111"}}));

        InOrder order = inOrder(orderAcknowledgeService, coupangApiClient);           // D27 — 발주처리 → 송장 등록
        order.verify(orderAcknowledgeService).acknowledgeForReservation(List.of(3823839899L));
        order.verify(coupangApiClient).post(anyString(), anyString(), any());
        verify(internalShipmentStageService).clearAfterShipNow(List.of(55L));
        verify(shipmentParcelRecorder).recordRepresentative(shipment, "111", "CJGLS", null);       // 성공 뒤 기록(D22)
        assertThat(result.succeeded()).isEqualTo(1);
        assertThat(result.matchedOrders()).isEqualTo(1);
        assertThat(result.failed()).isEmpty();
    }

    @Test
    void shipStoredInvoices_acknowledgesThenSendsStoredCarrier() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine base = line(account, "302012345678", "4000019469460", "3823839899", OrderStatus.PAID);
        OrderShipment shipment = base.getOrderShipment().toBuilder().id(55L)
                .internalStage(InternalShipmentStage.INTERNAL_PREPARING).build();
        OrderLine internal = base.toBuilder().orderShipment(shipment).build();
        given(orderLineRepository.findWithAccountByOrderShipment_IdIn(any())).willReturn(List.of(internal));
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(internal));
        given(orderAcknowledgeService.acknowledgeForReservation(List.of(3823839899L)))
                .willReturn(new ReservationAckResult(List.of("302012345678"), List.of()));
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302012345678"));

        ShipmentConfirmResult result = service.shipStoredInvoices(List.of(
                new ReservedInvoice(55L, "4000019469460", "HANJIN", List.of("777"))));

        InOrder order = inOrder(orderAcknowledgeService, coupangApiClient);           // D18 · D27 — 발주처리 → 송장 등록
        order.verify(orderAcknowledgeService).acknowledgeForReservation(List.of(3823839899L));
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        order.verify(coupangApiClient).post(anyString(), body.capture(), any());
        assertThat(body.getValue()).contains("\"deliveryCompanyCode\":\"HANJIN\"").contains("\"invoiceNumber\":\"777\"");
        verify(carrierCodeService, never()).resolveDeliveryCompanyCode(any());       // 저장된 택배사 코드 그대로
        verify(internalShipmentStageService).clearAfterShipNow(List.of(55L));
        verify(shipmentParcelRecorder).recordRepresentative(shipment, "777", "HANJIN", null);       // 성공 뒤 기록(D22)
        assertThat(result.succeeded()).isEqualTo(1);
        assertThat(result.failed()).isEmpty();
    }

    @Test
    void sendReservedInvoices_sendsEachBoxOwnInvoiceWhenOrderHasTwoBoxes() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine base1 = line(account, "302012345678", "4000019469460", "3823839899");
        OrderLine base2 = line(account, "302012345679", "4000019469460", "3823839900");
        OrderLine l1 = base1.toBuilder().orderShipment(base1.getOrderShipment().toBuilder().id(55L).build()).build();
        OrderLine l2 = base2.toBuilder().orderShipment(base2.getOrderShipment().toBuilder().id(56L).build()).build();
        given(orderLineRepository.findWithAccountByOrderShipment_IdIn(any())).willReturn(List.of(l1, l2));
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(l1, l2));
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any()))
                .willReturn(responseAllSuccess("302012345678"), responseAllSuccess("302012345679"));

        ReservedInvoiceResult result = service.sendReservedInvoices(List.of(
                new ReservedInvoice(55L, "4000019469460", "HANJIN", List.of("111")),
                new ReservedInvoice(56L, "4000019469460", "HANJIN", List.of("222"))));

        // 같은 주문의 배송 묶음 둘 = POST 둘 — 한 POST 에 묶이면 둘째 묶음이 첫 묶음 송장(111)으로 나간다.
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient, times(2)).post(anyString(), body.capture(), any());
        assertThat(body.getAllValues().get(0)).contains("\"invoiceNumber\":\"111\"").doesNotContain("\"invoiceNumber\":\"222\"");
        assertThat(body.getAllValues().get(1)).contains("\"invoiceNumber\":\"222\"").doesNotContain("\"invoiceNumber\":\"111\"");
        assertThat(result.succeededShipmentIds()).containsExactly(55L, 56L);
    }

    @Test
    void reservedSend_differentListsRecordPerBundle() throws Exception {
        TwoBundles two = twoBundles();

        service.sendReservedInvoices(List.of(
                new ReservedInvoice(55L, "4000019469460", "HANJIN", List.of("111", "333")),
                new ReservedInvoice(56L, "4000019469460", "HANJIN", List.of("222"))));

        verify(shipmentParcelRecorder).recordRepresentative(two.s55(), "111", "HANJIN", null);
        verify(shipmentParcelRecorder).recordExtras(two.s55(), List.of("333"), "HANJIN", null);
        verify(shipmentParcelRecorder).recordRepresentative(two.s56(), "222", "HANJIN", null);
        verify(shipmentParcelRecorder, never()).recordExtras(eq(two.s56()), any(), any(), any());
    }

    @Test
    void reservedSend_sameListOnTwoBundlesIsSkipped() throws Exception {
        twoBundles();

        service.sendReservedInvoices(List.of(
                new ReservedInvoice(55L, "4000019469460", "HANJIN", List.of("111", "222")),
                new ReservedInvoice(56L, "4000019469460", "HANJIN", List.of("111", "222"))));

        verify(shipmentParcelRecorder, never()).recordRepresentative(any(), any(), any(), any());
        verify(shipmentParcelRecorder, never()).recordExtras(any(), any(), any(), any());
    }

    @Test
    void reservedSend_overlappingNumberIsSkipped() throws Exception {
        twoBundles();

        service.sendReservedInvoices(List.of(
                new ReservedInvoice(55L, "4000019469460", "HANJIN", List.of("111", "333")),
                new ReservedInvoice(56L, "4000019469460", "HANJIN", List.of("111", "444"))));

        verify(shipmentParcelRecorder, never()).recordRepresentative(any(), any(), any(), any());
        verify(shipmentParcelRecorder, never()).recordExtras(any(), any(), any(), any());
    }

    @Test
    void reservedSend_partialBundlesOfSameListOrderIsSkipped() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine base1 = line(account, "302012345678", "4000019469460", "3823839899");
        OrderLine base2 = line(account, "302012345679", "4000019469460", "3823839900");
        OrderLine l1 = base1.toBuilder().orderShipment(base1.getOrderShipment().toBuilder().id(55L).build()).build();
        OrderLine l2 = base2.toBuilder().orderShipment(base2.getOrderShipment().toBuilder().id(56L).build()).build();
        given(orderLineRepository.findWithAccountByOrderShipment_IdIn(any())).willReturn(List.of(l1));
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(l1, l2));
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302012345678"));

        ReservedInvoiceResult result = service.sendReservedInvoices(List.of(
                new ReservedInvoice(55L, "4000019469460", "HANJIN", List.of("111", "222"))));

        assertThat(result.succeededShipmentIds()).containsExactly(55L);
        verify(shipmentParcelRecorder, never()).recordRepresentative(any(), any(), any(), any());
        verify(shipmentParcelRecorder, never()).recordExtras(any(), any(), any(), any());
    }

    /** Two bundles 55 · 56 of one order, both sent successfully. */
    private TwoBundles twoBundles() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine base1 = line(account, "302012345678", "4000019469460", "3823839899");
        OrderLine base2 = line(account, "302012345679", "4000019469460", "3823839900");
        OrderShipment s55 = base1.getOrderShipment().toBuilder().id(55L).build();
        OrderShipment s56 = base2.getOrderShipment().toBuilder().id(56L).build();
        OrderLine l1 = base1.toBuilder().orderShipment(s55).build();
        OrderLine l2 = base2.toBuilder().orderShipment(s56).build();
        given(orderLineRepository.findWithAccountByOrderShipment_IdIn(any())).willReturn(List.of(l1, l2));
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(l1, l2));
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any()))
                .willReturn(responseAllSuccess("302012345678"), responseAllSuccess("302012345679"));
        return new TwoBundles(s55, s56);
    }

    private record TwoBundles(OrderShipment s55, OrderShipment s56) {
    }

    @Test
    void confirm_releasesPartiallyCancelledInternalShipmentWithoutSending() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine base = line(account, "302012345678", "4000019469460", "3823839899", OrderStatus.PAID);
        OrderShipment shipment = base.getOrderShipment().toBuilder().id(55L)
                .internalStage(InternalShipmentStage.AWAITING_SHIPMENT).build();
        OrderLine partial = base.toBuilder().orderShipment(shipment).orderQty(2).cancelQty(1).build();
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(partial));
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.COUPANG)).willReturn("CJGLS");

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"4000019469460", "111"}}));

        verify(orderAcknowledgeService, never()).acknowledgeForReservation(anyList());   // D27 × D16 — ② 직전 판정
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
        verify(internalShipmentStageService).releasePartialCancel(List.of(55L));          // D17 — RELEASED + 「내부 상품준비중」
        verify(shipmentParcelRecorder, never()).record(any(), any(), any(), any());
        assertThat(result.succeeded()).isZero();
        assertThat(result.failed()).extracting(ShipmentConfirmResult.FailedBox::resultCode).containsExactly("PARTIAL_CANCEL");
    }

    @Test
    void confirmManual_rejectsInternalStageShipment() {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine base = line(account, "302012345678", "4000019469460", "8001", OrderStatus.PAID);
        OrderLine anchor = base.toBuilder().orderShipment(base.getOrderShipment().toBuilder()
                .internalStage(InternalShipmentStage.INTERNAL_PREPARING).build()).build();
        given(orderLineRepository.findWithAccountAndSellerById(1L)).willReturn(Optional.of(anchor));
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(anchor));

        assertThatThrownBy(() -> service.confirmManual(new ManualShipmentRequest(1L, "CJGLS", "123456789")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ShipmentConfirmServiceImpl.INTERNAL_STAGE_MANUAL_MESSAGE);    // D27 — 400
        verify(shipmentParcelRecorder, never()).record(any(), any(), any(), any());
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
    }

    private int dtoCount(String body) {
        try {
            return objectMapper.readTree(body).get("orderSheetInvoiceApplyDtos").size();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private MarketplaceAccount account(Long id, Platform platform, String vendorId) {
        Seller seller = Seller.builder().id(id).sellerName("셀러" + id).businessRegistration("123-45-6789" + id).build();
        return MarketplaceAccountFixture.coupangStubBuilder(vendorId, null)
                .id(id).seller(seller).platform(platform)
                .isActive(true).build();
    }

    private OrderLine line(MarketplaceAccount account, String boxId, String orderId, String itemId) {
        return line(account, boxId, orderId, itemId, OrderStatus.PREPARING);
    }

    /**
     * core 라인 1건 + 그 쿠팡 거울을 만든다. 라인 id 는 {@code itemId} 를 그대로 쓴다(테스트 안에서 유일).
     *
     * <p>박스 id 는 배송 묶음에, vendorItemId 는 거울에 있다(2609_26 D2·D3).
     */
    private OrderLine line(MarketplaceAccount account, String boxId, String orderId, String itemId,
                           OrderStatus status) {
        Order order = Order.builder()
                .marketplaceAccount(account).platform(account.getPlatform())
                .externalOrderId(orderId).build();
        OrderShipment shipment = (boxId == null) ? null
                : OrderShipment.builder().order(order).externalShipmentId(boxId).build();
        OrderLine line = OrderLine.builder()
                .id(Long.parseLong(itemId)).order(order).orderShipment(shipment)
                .orderQty(1).cancelQty(0).holdQty(0).status(status).build();
        mirrors.put(line.getId(), CoupangOrderLine.builder()
                .id(line.getId()).orderLine(line).marketplaceAccount(account)
                .shipmentBoxId(boxId).orderIdRaw(orderId).vendorItemId(itemId)
                .build());
        return line;
    }

    /** 택배사 고정 양식 xlsx 생성: 헤더(10칸) + 데이터행(주문번호 col5, 운송장번호 col6). */
    private MockMultipartFile xlsx(Object[][] rows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("발송처리");
            String[] headers = {"NO", "배송일", "계정", "송하인명", "수하인명", "주문번호", "운송장번호", "내품수량", "운임구분", "택배사"};
            Row header = sheet.createRow(0);
            for (int c = 0; c < headers.length; c++) {
                header.createCell(c).setCellValue(headers[c]);
            }
            int r = 1;
            for (Object[] row : rows) {
                Row dataRow = sheet.createRow(r++);
                setCell(dataRow, 5, row[0]);   // 주문번호
                setCell(dataRow, 6, row[1]);   // 운송장번호
            }
            wb.write(out);
            return new MockMultipartFile("file", "carrier.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", out.toByteArray());
        }
    }

    private void setCell(Row row, int col, Object value) {
        if (value instanceof Long l) {
            row.createCell(col).setCellValue(l);        // 숫자셀
        } else {
            row.createCell(col).setCellValue((String) value);
        }
    }

    private String responseAllSuccess(String... boxIds) {
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < boxIds.length; i++) {
            if (i > 0) list.append(",");
            list.append("{\"shipmentBoxId\":\"").append(boxIds[i])
                    .append("\",\"succeed\":true,\"resultCode\":\"OK\",\"resultMessage\":\"\"}");
        }
        return "{\"code\":200,\"data\":{\"responseCode\":0,\"responseList\":[" + list + "]}}";
    }

    /** 쿠팡 단건 발주서 응답: 박스 1개 × vendorItemId 2개(합포장). */
    private String singleOrderTwoLines() {
        return """
            {"code":200,"data":[
              {"orderId":"4000019469460","shipmentBoxId":"302012345678","status":"INSTRUCT",
               "orderItems":[
                 {"vendorItemId":"3823839899","shippingCount":1},
                 {"vendorItemId":"3823839900","shippingCount":2,"cancelCount":1}
               ]}
            ]}
            """;
    }

    /** 쿠팡 단건 발주서 응답: 전량 확정취소 라인 1개 + 정상 라인 1개. */
    private String singleOrderOneCancelledLine() {
        return """
            {"code":200,"data":[
              {"orderId":"4000","shipmentBoxId":"302","status":"INSTRUCT",
               "orderItems":[
                 {"vendorItemId":"5001","shippingCount":1,"cancelCount":1},
                 {"vendorItemId":"5002","shippingCount":1}
               ]}
            ]}
            """;
    }

    /** 박스 2개 중 첫 박스만 성공. */
    private String responseMixed() {
        return "{\"code\":200,\"data\":{\"responseCode\":1,\"responseList\":["
                + "{\"shipmentBoxId\":\"9001\",\"succeed\":true,\"resultCode\":\"OK\",\"resultMessage\":\"\"},"
                + "{\"shipmentBoxId\":\"9002\",\"succeed\":false,"
                + "\"resultCode\":\"DUPLICATE_INVOICE_NUMBER\",\"resultMessage\":\"중복 송장번호\"}]}}";
    }

    /** 쿠팡 단건 발주서 응답: 이미 배송중인 박스. */
    private String singleOrderDelivering() {
        return """
            {"code":200,"data":[
              {"orderId":"4000","shipmentBoxId":"302","status":"DELIVERING",
               "orderItems":[
                 {"vendorItemId":"5001","shippingCount":1}
               ]}
            ]}
            """;
    }

    /** 쿠팡 단건 발주서 응답: 상태는 정상(INSTRUCT)인데 라인이 전량 확정취소. */
    private String singleOrderAllCancelled() {
        return """
            {"code":200,"data":[
              {"orderId":"4000","shipmentBoxId":"302","status":"INSTRUCT",
               "orderItems":[
                 {"vendorItemId":"5001","shippingCount":1,"cancelCount":1}
               ]}
            ]}
            """;
    }

    private String responsePartialFail() {
        return "{\"code\":200,\"data\":{\"responseCode\":1,\"responseList\":["
                + "{\"shipmentBoxId\":\"302\",\"succeed\":false,"
                + "\"resultCode\":\"DUPLICATE_INVOICE_NUMBER\",\"resultMessage\":\"중복 송장번호\"}]}}";
    }

    // ---- FEATURE_2610_17 / D2 · D21 · D47 ----

    private MarketplaceAccount elevenst() {
        return MarketplaceAccountFixture.elevenstStubBuilder("KEY").id(5L).build();
    }

    @Test
    void confirm_elevenstPreparing_oneShipCallPerDeliveryNumber_andWriteBack() throws Exception {
        MarketplaceAccount eleven = elevenst();
        OrderLine l1 = line(eleven, "D1", "7001", "71", OrderStatus.PREPARING);
        OrderLine l2 = line(eleven, "D1", "7002", "72", OrderStatus.PREPARING);   // bundled under the same dlvNo
        given(orderLineRepository.findByExternalOrderId("7001")).willReturn(List.of(l1));
        given(orderLineRepository.findByExternalOrderId("7002")).willReturn(List.of(l2));
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.ELEVENST)).willReturn("00034");

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"7001", "INV1"}, {"7002", "INV2"}}));

        verify(elevenstOrderActions).ship(eq(eleven), eq("D1"), eq("00034"), eq("INV1"), any());
        assertThat(result.matchedOrders()).isEqualTo(2);
        assertThat(result.succeeded()).isEqualTo(1);
        ArgumentCaptor<List<OrderLine>> saved = ArgumentCaptor.forClass(List.class);
        verify(orderLineRepository).saveAll(saved.capture());
        assertThat(saved.getValue()).extracting(OrderLine::getStatus).containsOnly(OrderStatus.SHIPPED);
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
    }

    @Test
    void confirm_elevenstPaid_isSkippedWithAcknowledgeFirstReason() throws Exception {
        OrderLine paid = line(elevenst(), "D2", "7003", "73", OrderStatus.PAID);
        given(orderLineRepository.findByExternalOrderId("7003")).willReturn(List.of(paid));

        ShipmentConfirmResult result = service.confirm(xlsx(new Object[][]{{"7003", "INV3"}}));

        assertThat(result.skipped()).extracting(ShipmentConfirmResult.SkippedOrder::reason)
                .containsExactly("11번가에서 발주처리를 먼저 해 주세요.");
        verify(elevenstOrderActions, never()).ship(any(), any(), any(), any(), any());
    }

    @Test
    void confirmManual_elevenst_paidAndShippedAreRefused() {
        OrderLine paid = line(elevenst(), "D3", "7004", "74", OrderStatus.PAID);
        OrderLine shipped = line(elevenst(), "D4", "7005", "75", OrderStatus.SHIPPED);
        given(orderLineRepository.findWithAccountAndSellerById(74L)).willReturn(Optional.of(paid));
        given(orderLineRepository.findWithAccountAndSellerById(75L)).willReturn(Optional.of(shipped));

        assertThatThrownBy(() -> service.confirmManual(new ManualShipmentRequest(74L, "00034", "INV")))
                .hasMessage("11번가 주문은 [발주처리] 뒤에 송장을 등록할 수 있습니다.");
        assertThatThrownBy(() -> service.confirmManual(new ManualShipmentRequest(75L, "00034", "INV")))
                .hasMessage("11번가는 송장 수정을 지원하지 않습니다. 11번가 셀러오피스에서 고쳐 주세요.");
        verify(elevenstOrderActions, never()).ship(any(), any(), any(), any(), any());
    }

    @Test
    void confirmManual_extraInvoicesRecordedAfterSend() throws Exception {
        MarketplaceAccount account = account(1L, Platform.COUPANG, "A001");
        OrderLine anchor = line(account, "302012345678", "4000019469460", "8001");
        OrderLine l2 = line(account, "302012345678", "4000019469460", "8002");
        OrderLine l3 = line(account, "302012345678", "4000019469460", "8003");
        given(orderLineRepository.findWithAccountAndSellerById(1L)).willReturn(Optional.of(anchor));
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(anchor, l2, l3));
        given(carrierCodeService.validateDeliveryCompanyCode("CJGLS", Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302012345678"));

        service.confirmManual(new ManualShipmentRequest(1L, "CJGLS", " 123456789 ", null, null, null, null,
                List.of("222-1", "333")));

        verify(shipmentParcelRecorder).recordRepresentative(anchor.getOrderShipment(), "123456789", "CJGLS", null);
        verify(shipmentParcelRecorder).recordExtras(anchor.getOrderShipment(), List.of("222-1", "333"), "CJGLS", null);
    }

    @Test
    void confirmManual_splitWithExtrasIsRefused() {
        MarketplaceAccount eleven = elevenst();
        OrderLine anchor = line(eleven, "D5", "7006", "76", OrderStatus.PREPARING);
        lenient().when(orderLineRepository.findWithAccountAndSellerById(76L)).thenReturn(Optional.of(anchor));
        lenient().when(orderLineRepository.findByExternalOrderId("7006")).thenReturn(List.of(anchor));
        lenient().when(carrierCodeService.validateDeliveryCompanyCode("00012", Platform.ELEVENST)).thenReturn("00012");

        assertThatThrownBy(() -> service.confirmManual(new ManualShipmentRequest(76L, "00012", "111",
                ManualShipmentRequest.MODE_SPLIT, List.of(76L),
                List.of(new ManualShipmentRequest.Split("111", 1), new ManualShipmentRequest.Split("112", 1)),
                null, List.of("222"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ShipmentConfirmServiceImpl.SPLIT_EXTRA_MESSAGE);
        verify(elevenstOrderActions, never()).ship(any(), any(), any(), any(), any());
        verifyNoInteractions(elevenstManualShipper);
    }

    @Test
    void confirmManual_elevenstPreparing_shipsTheDeliveryNumber() {
        MarketplaceAccount eleven = elevenst();
        OrderLine anchor = line(eleven, "D5", "7006", "76", OrderStatus.PREPARING);
        given(orderLineRepository.findWithAccountAndSellerById(76L)).willReturn(Optional.of(anchor));
        given(orderLineRepository.findByExternalOrderId("7006")).willReturn(List.of(anchor));
        given(carrierCodeService.validateDeliveryCompanyCode("00012", Platform.ELEVENST)).willReturn("00012");

        ManualShipmentResult result = service.confirmManual(new ManualShipmentRequest(76L, "00012", "1234-5678"));

        verify(elevenstOrderActions).ship(eq(eleven), eq("D5"), eq("00012"), eq("12345678"), any());
        assertThat(result.mode()).isEqualTo("CREATE");
        assertThat(result.resultStatus()).isEqualTo("SHIPPED");
    }
    // ---------- market-direct (FEATURE_2612_02) ----------

    /** The same line on a bundle with an id (and the market-direct flag). */
    private static OrderLine onBundle(OrderLine line, Long shipmentId, boolean marketDirect) {
        return line.toBuilder()
                .orderShipment(line.getOrderShipment().toBuilder().id(shipmentId).marketDirectDelivery(marketDirect)
                        .build())
                .build();
    }

    private static ShipmentParcel representative(Long id, OrderShipment shipment, String invoiceNumber) {
        return ShipmentParcel.builder().id(id).orderShipment(shipment).invoiceNumber(invoiceNumber)
                .representative(true).build();
    }

    /** Two accounts, one invoice: order 100 (account 1) then order 200 (account 2, bundle 201). */
    private OrderLine givenTwoAccountsShareOneInvoice(OrderStatus firstStatus) {
        MarketplaceAccount account1 = account(1L, Platform.COUPANG, "A001");
        MarketplaceAccount account2 = account(2L, Platform.COUPANG, "A002");
        OrderLine first = line(account1, "302000000100", "100", "8100", firstStatus);
        OrderLine second = onBundle(line(account2, "302000000200", "200", "8200"), 201L, false);
        given(orderLineRepository.findByExternalOrderId("100")).willReturn(List.of(first));
        given(orderLineRepository.findByExternalOrderId("200")).willReturn(List.of(second));
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        if (firstStatus == OrderStatus.SHIPPED) {
            // order 100 is skipped as already shipped — only order 200 is posted
            given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302000000200"));
        } else {
            given(coupangApiClient.post(anyString(), anyString(), any()))
                    .willReturn(responseAllSuccess("302000000100"), responseAllSuccess("302000000200"));
        }
        return second;
    }

    @SuppressWarnings("unchecked")
    private Collection<Long> capturedMarketDirectIds() {
        ArgumentCaptor<Collection<Long>> ids = ArgumentCaptor.forClass(Collection.class);
        verify(orderShipmentRepository).markMarketDirectDelivery(ids.capture());
        return ids.getValue();
    }

    @Test
    void testConfirmSendsSecondAccountAsMarketDirect() throws Exception {
        OrderLine second = givenTwoAccountsShareOneInvoice(OrderStatus.PREPARING);
        given(shipmentParcelRepository.findByOrderShipment_IdIn(any()))
                .willReturn(List.of(representative(9001L, second.getOrderShipment(), "555000111222")));

        service.confirm(xlsx(new Object[][]{{"100", "555000111222"}, {"200", "555000111222"}}));

        ArgumentCaptor<String> bodies = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient, times(2)).post(anyString(), bodies.capture(), any());
        JsonNode firstDto = objectMapper.readTree(bodies.getAllValues().get(0)).get("orderSheetInvoiceApplyDtos").get(0);
        JsonNode secondDto = objectMapper.readTree(bodies.getAllValues().get(1)).get("orderSheetInvoiceApplyDtos").get(0);
        assertThat(firstDto.get("deliveryCompanyCode").asText()).isEqualTo("CJGLS");
        assertThat(firstDto.get("invoiceNumber").asText()).isEqualTo("555000111222");
        assertThat(secondDto.get("deliveryCompanyCode").asText()).isEqualTo("DIRECT");
        assertThat(secondDto.get("invoiceNumber").asText()).isEqualTo("777777777777");
        assertThat(capturedMarketDirectIds()).containsExactly(201L);
    }

    @Test
    void testConfirmCountsAlreadyShippedFirstAccount() throws Exception {
        OrderLine second = givenTwoAccountsShareOneInvoice(OrderStatus.SHIPPED);
        given(shipmentParcelRepository.findByOrderShipment_IdIn(any()))
                .willReturn(List.of(representative(9001L, second.getOrderShipment(), "555000111222")));

        ShipmentConfirmResult result = service.confirm(
                xlsx(new Object[][]{{"100", "555000111222"}, {"200", "555000111222"}}));

        ArgumentCaptor<String> bodies = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient, times(1)).post(anyString(), bodies.capture(), any());
        JsonNode dto = objectMapper.readTree(bodies.getValue()).get("orderSheetInvoiceApplyDtos").get(0);
        assertThat(dto.get("deliveryCompanyCode").asText()).isEqualTo("DIRECT");
        assertThat(dto.get("invoiceNumber").asText()).isEqualTo("777777777777");
        assertThat(result.skipped()).extracting(ShipmentConfirmResult.SkippedOrder::orderId).contains("100");
        assertThat(capturedMarketDirectIds()).containsExactly(201L);
    }

    @Test
    void testConfirmMarketDirectWithoutRealRepresentativeLeavesFlagOff() throws Exception {
        givenTwoAccountsShareOneInvoice(OrderStatus.PREPARING);
        given(shipmentParcelRepository.findByOrderShipment_IdIn(any())).willReturn(List.of());

        service.confirm(xlsx(new Object[][]{{"100", "555000111222"}, {"200", "555000111222"}}));

        ArgumentCaptor<String> bodies = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient, times(2)).post(anyString(), bodies.capture(), any());
        JsonNode secondDto = objectMapper.readTree(bodies.getAllValues().get(1)).get("orderSheetInvoiceApplyDtos").get(0);
        assertThat(secondDto.get("deliveryCompanyCode").asText()).isEqualTo("DIRECT");
        assertThat(secondDto.get("invoiceNumber").asText()).isEqualTo("777777777777");
        verify(orderShipmentRepository, never()).markMarketDirectDelivery(any());
    }

    @Test
    void testConfirmSameAccountKeepsRealInvoice() throws Exception {
        MarketplaceAccount account1 = account(1L, Platform.COUPANG, "A001");
        given(orderLineRepository.findByExternalOrderId("100"))
                .willReturn(List.of(line(account1, "302000000100", "100", "8100")));
        given(orderLineRepository.findByExternalOrderId("300"))
                .willReturn(List.of(line(account1, "302000000300", "300", "8300")));
        given(carrierCodeService.resolveDeliveryCompanyCode(Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any()))
                .willReturn(responseAllSuccess("302000000100", "302000000300"));

        service.confirm(xlsx(new Object[][]{{"100", "555000111222"}, {"300", "555000111222"}}));

        ArgumentCaptor<String> bodies = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient, times(1)).post(anyString(), bodies.capture(), any());
        JsonNode dtos = objectMapper.readTree(bodies.getValue()).get("orderSheetInvoiceApplyDtos");
        assertThat(dtos).hasSize(2);
        for (JsonNode dto : dtos) {
            assertThat(dto.get("deliveryCompanyCode").asText()).isEqualTo("CJGLS");
            assertThat(dto.get("invoiceNumber").asText()).isEqualTo("555000111222");
        }
        verify(orderShipmentRepository, never()).markMarketDirectDelivery(any());
    }

    /** Coupang anchor 8001 on bundle 55 with the given status and flag. */
    private OrderLine givenManualAnchor(OrderStatus status, boolean marketDirect) {
        MarketplaceAccount account1 = account(1L, Platform.COUPANG, "A001");
        OrderLine anchor = onBundle(line(account1, "302012345678", "4000019469460", "8001", status), 55L,
                marketDirect);
        given(orderLineRepository.findWithAccountAndSellerById(8001L)).willReturn(Optional.of(anchor));
        given(orderLineRepository.findByExternalOrderId("4000019469460")).willReturn(List.of(anchor));
        return anchor;
    }

    private static ManualShipmentRequest marketDirectRequest(String carrier, String invoice) {
        return new ManualShipmentRequest(8001L, carrier, invoice, null, null, null, null, null, true);
    }

    @Test
    void testManualMarketDirectSendsDirectAndKeepsRealInvoice() throws Exception {
        OrderLine anchor = givenManualAnchor(OrderStatus.PREPARING, false);
        given(carrierCodeService.validateDeliveryCompanyCode("CJGLS", Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302012345678"));
        given(shipmentParcelRepository.findByOrderShipment_IdIn(any()))
                .willReturn(List.of(representative(9002L, anchor.getOrderShipment(), "555000111222")));

        ManualShipmentResult result = service.confirmManual(marketDirectRequest("CJGLS", "555000111222"));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient).post(anyString(), body.capture(), any());
        JsonNode dto = objectMapper.readTree(body.getValue()).get("orderSheetInvoiceApplyDtos").get(0);
        assertThat(dto.get("deliveryCompanyCode").asText()).isEqualTo("DIRECT");
        assertThat(dto.get("invoiceNumber").asText()).isEqualTo("777777777777");
        verify(shipmentParcelRecorder).recordRepresentative(anchor.getOrderShipment(), "555000111222", "CJGLS", null);
        assertThat(capturedMarketDirectIds()).containsExactly(55L);
        assertThat(result.mode()).isEqualTo("CREATE");
        assertThat(result.marketDirectDelivery()).isTrue();
        assertThat(result.resultStatus()).isEqualTo("SHIPPED");
    }

    @Test
    void testManualMarketDirectWithPlaceholderRepresentativeLeavesFlagOff() throws Exception {
        OrderLine anchor = givenManualAnchor(OrderStatus.PREPARING, false);
        given(carrierCodeService.validateDeliveryCompanyCode("CJGLS", Platform.COUPANG)).willReturn("CJGLS");
        given(coupangProperties.getInvoicesPath()).willReturn(INVOICES_PATH);
        given(coupangApiClient.post(anyString(), anyString(), any())).willReturn(responseAllSuccess("302012345678"));
        given(shipmentParcelRepository.findByOrderShipment_IdIn(any()))
                .willReturn(List.of(representative(9003L, anchor.getOrderShipment(), "777777777777")));

        ManualShipmentResult result = service.confirmManual(marketDirectRequest("CJGLS", "555000111222"));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(coupangApiClient).post(anyString(), body.capture(), any());
        JsonNode dto = objectMapper.readTree(body.getValue()).get("orderSheetInvoiceApplyDtos").get(0);
        assertThat(dto.get("deliveryCompanyCode").asText()).isEqualTo("DIRECT");
        assertThat(dto.get("invoiceNumber").asText()).isEqualTo("777777777777");
        verify(orderShipmentRepository, never()).markMarketDirectDelivery(any());
        assertThat(result.mode()).isEqualTo("CREATE");
        assertThat(result.marketDirectDelivery()).isTrue();
    }

    @Test
    void testManualMarketDirectRejectsPlaceholderValues() throws Exception {
        givenManualAnchor(OrderStatus.PREPARING, false);
        given(carrierCodeService.validateDeliveryCompanyCode("CJGLS", Platform.COUPANG)).willReturn("CJGLS");
        given(carrierCodeService.validateDeliveryCompanyCode("DIRECT", Platform.COUPANG)).willReturn("DIRECT");

        assertThatThrownBy(() -> service.confirmManual(marketDirectRequest("CJGLS", "777777777777")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(MarketDirectDelivery.PLACEHOLDER_INVOICE_MESSAGE);
        assertThatThrownBy(() -> service.confirmManual(marketDirectRequest("DIRECT", "555000111222")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(MarketDirectDelivery.DIRECT_CARRIER_MESSAGE);
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
    }

    @Test
    void testManualMarketDirectRejectedForShippedOrder() throws Exception {
        givenManualAnchor(OrderStatus.SHIPPED, false);

        assertThatThrownBy(() -> service.confirmManual(marketDirectRequest("CJGLS", "555000111222")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(MarketDirectDelivery.UPDATE_MODE_MESSAGE);
        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
    }

    @Test
    void testManualOnMarketDirectBundleUpdatesLocallyOnly() throws Exception {
        OrderLine anchor = givenManualAnchor(OrderStatus.SHIPPED, true);
        given(carrierCodeService.validateDeliveryCompanyCode("CJGLS", Platform.COUPANG)).willReturn("CJGLS");

        ManualShipmentResult result = service.confirmManual(new ManualShipmentRequest(8001L, "CJGLS", "555000999888"));

        verify(coupangApiClient, never()).post(anyString(), anyString(), any());
        verify(shipmentParcelRecorder, times(1)).syncMarketInvoices(anchor.getOrderShipment(),
                List.of("555000999888"), "CJGLS", null);
        assertThat(result.mode()).isEqualTo("UPDATE");
        assertThat(result.sentLines()).isZero();
        assertThat(result.succeeded()).isEqualTo(1);
        assertThat(result.marketDirectDelivery()).isTrue();
    }

    @Test
    void testManualMarketDirectRejectedForNonCoupang() {
        MarketplaceAccount eleven = elevenst();
        OrderLine anchor = line(eleven, "D5", "7006", "76", OrderStatus.PREPARING);
        given(orderLineRepository.findWithAccountAndSellerById(76L)).willReturn(Optional.of(anchor));

        assertThatThrownBy(() -> service.confirmManual(
                new ManualShipmentRequest(76L, "00012", "1234-5678", null, null, null, null, null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(MarketDirectDelivery.COUPANG_ONLY_MESSAGE);
    }
}
