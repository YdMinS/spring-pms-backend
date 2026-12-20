package com.pms.service.listing;

import com.pms.domain.GeneratedProductData;
import com.pms.domain.GrandTotalSend;
import com.pms.domain.ListingStatus;
import com.pms.domain.ListingUpdateItem;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.MasterProduct;
import com.pms.domain.MasterSaleStatus;
import com.pms.domain.OptionApprovalStatus;
import com.pms.domain.Platform;
import com.pms.domain.PlatformCategory;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.Seller;
import com.pms.dto.request.ListingUpdateSelectionRequest;
import com.pms.dto.response.ListingRegisterResponse;
import com.pms.dto.response.ListingStatusResponse;
import com.pms.dto.response.ListingSyncResponse;
import com.pms.dto.response.ListingUpdatePreviewResponse;
import com.pms.dto.response.MarketOptionResponse;
import com.pms.exception.BusinessException;
import com.pms.exception.ResourceNotFoundException;
import com.pms.fixture.MarketplaceAccountFixture;
import com.pms.repository.GeneratedProductDataRepository;
import com.pms.repository.MarketplaceAccountRepository;
import com.pms.repository.PlatformCategoryRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.pms.domain.ListingUpdateItem.DISPLAY_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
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
 * Orchestration (FEATURE_2608_06 / 3c): register state promotion (no approval wait), fetch-status option sync
 * on SELLING, and the sync-approvals sweep isolating a per-listing failure. FEATURE_2610_34: register and
 * updateRequest store the 총 수량 state and category memory the adapter reports, and register returns the notice line.
 */
@ExtendWith(MockitoExtension.class)
class ListingRegistrationServiceTest {

    @Mock private ProductListingRepository productListingRepository;
    @Mock private ProductListingOptionRepository productListingOptionRepository;
    @Mock private GeneratedProductDataRepository generatedProductDataRepository;
    @Mock private MarketplaceAccountRepository marketplaceAccountRepository;
    @Mock private ListingChannelResolver resolver;
    @Mock private ListingChannel adapter;
    @Mock private TagMergeService tagMergeService;
    @Mock private MarketPriceApplier marketPriceApplier;
    @Mock private PlatformCategoryRepository platformCategoryRepository;
    @InjectMocks private ListingRegistrationServiceImpl service;

    private static final Long CELL_ID = 100L;
    private static final Long SELLER_ID = 7L;

    private ProductListing cell(ListingStatus status, String platformProductId) {
        return ProductListing.builder().id(CELL_ID).platform(Platform.COUPANG).name("셀")
                .seller(Seller.builder().id(SELLER_ID).build())
                .status(status).platformProductId(platformProductId).build();
    }

    private MarketplaceAccount account() {
        return MarketplaceAccountFixture.coupangStubBuilder("V1", null).isActive(true).build();
    }

    private ProductListingOption option() {
        return ProductListingOption.builder().id(50L).optionName("기본")
                .sellingPrice(new BigDecimal("6000")).build();   // @Builder.Default approvalStatus = NOT_APPROVED
    }

    private void stubAccountAndAdapter() {
        given(marketplaceAccountRepository.findBySeller_IdAndPlatform(eq(SELLER_ID), eq(Platform.COUPANG)))
                .willReturn(Optional.of(account()));
        given(resolver.resolve(Platform.COUPANG)).willReturn(adapter);
        // FEATURE_2610_34: a revision that reports nothing about 총 수량 (lenient — register tests never revise).
        lenient().when(adapter.updateAndReport(any(), any(), any(), any())).thenReturn(PushOutcome.unchanged(null));
    }

    // (a) register happy: DRAFT + gen → SUBMITTED + platformProductId; options untouched.
    @Test
    void register_draftWithGen_promotesToSubmitted_optionsUnchanged() {
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell(ListingStatus.DRAFT, null)));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build()));
        stubAccountAndAdapter();
        // 42 register guard reads the options to confirm at least one is active (option() defaults active=true).
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(adapter.registerAndReport(any(), any(), any())).willReturn(PushOutcome.unchanged("SP-999"));

        ListingRegisterResponse response = service.register(CELL_ID);

        assertThat(response.getStatus()).isEqualTo("SUBMITTED");
        assertThat(response.getPlatformProductId()).isEqualTo("SP-999");

        ArgumentCaptor<ProductListing> captor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(ListingStatus.SUBMITTED);
        assertThat(captor.getValue().getPlatformProductId()).isEqualTo("SP-999");
        verify(productListingOptionRepository, never()).save(any());   // approval untouched at register
    }

    // (b) register guards: already registered → 400 & adapter untouched; gen missing → 400.
    @Test
    void register_notDraft_throwsAndAdapterNotCalled() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SELLING, "SP-1")));

        assertThatThrownBy(() -> service.register(CELL_ID)).isInstanceOf(IllegalArgumentException.class);
        verify(adapter, never()).registerAndReport(any(), any(), any());
    }

    // FEATURE_2612_17 / D13: a stopped master's listing is refused before anything else is read.
    @Test
    void register_stoppedMaster_isRejectedBeforeTheAdapter() {
        ProductListing stopped = cell(ListingStatus.DRAFT, null).toBuilder()
                .masterProduct(MasterProduct.builder().id(1L).name("생수").saleStatus(MasterSaleStatus.STOPPED).build())
                .build();
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(stopped));

        assertThatThrownBy(() -> service.register(CELL_ID))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("판매 중지된 상품입니다. [판매 재개] 를 먼저 누르세요.");
        verify(adapter, never()).registerAndReport(any(), any(), any());
    }

    @Test
    void register_noGeneratedData_throws() {
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell(ListingStatus.DRAFT, null)));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.register(CELL_ID)).isInstanceOf(IllegalArgumentException.class);
    }

    // 42: register with no active option → 400 & adapter never called (payload would be empty).
    @Test
    void register_noActiveOptions_throwsAndAdapterNotCalled() {
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell(ListingStatus.DRAFT, null)));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build()));
        stubAccountAndAdapter();
        ProductListingOption inactive = option().toBuilder().active(false).build();
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(inactive));

        assertThatThrownBy(() -> service.register(CELL_ID)).isInstanceOf(IllegalArgumentException.class);
        verify(adapter, never()).registerAndReport(any(), any(), any());
    }

    // account resolution: none → 404 (ResourceNotFoundException).
    @Test
    void register_accountMissing_throwsNotFound() {
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell(ListingStatus.DRAFT, null)));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build()));
        given(marketplaceAccountRepository.findBySeller_IdAndPlatform(eq(SELLER_ID), eq(Platform.COUPANG)))
                .willReturn(Optional.empty());

        assertThatThrownBy(() -> service.register(CELL_ID)).isInstanceOf(ResourceNotFoundException.class);
    }

    // 63: the orchestration delegates the registration policy to the adapter — validateRegistrable runs before
    // registerAndReport (channel-vocabulary-free). The Coupang required-attribute / notice details live in the adapter.
    @Test
    void register_delegatesValidateRegistrableBeforeRegister() {
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell(ListingStatus.DRAFT, null)));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build()));
        stubAccountAndAdapter();
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(adapter.registerAndReport(any(), any(), any())).willReturn(PushOutcome.unchanged("SP-1"));

        service.register(CELL_ID);

        InOrder inOrder = inOrder(adapter);
        inOrder.verify(adapter).validateRegistrable(any(), any(), any());
        inOrder.verify(adapter).registerAndReport(any(), any(), any());
    }

    // 63: validateRegistrable throwing (e.g. missing required attribute) blocks registerAndReport (never reached).
    @Test
    void register_validateRegistrableThrows_registerNotCalled() {
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell(ListingStatus.DRAFT, null)));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build()));
        stubAccountAndAdapter();
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        willThrow(new IllegalArgumentException("필수 카테고리 속성 누락"))
                .given(adapter).validateRegistrable(any(), any(), any());

        assertThatThrownBy(() -> service.register(CELL_ID)).isInstanceOf(IllegalArgumentException.class);
        verify(adapter, never()).registerAndReport(any(), any(), any());
    }

    // FEATURE_2610_34 / D2 · D9 · D18: a registration that passed without 총 수량 stores the category memory and the
    // listing state, and returns the notice line.
    @Test
    void register_passedWithoutGrandTotal_storesMemoryAndReturnsNotice() {
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell(ListingStatus.DRAFT, null)));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build()));
        stubAccountAndAdapter();
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        PlatformCategory category = PlatformCategory.builder().id(9L).platform(Platform.COUPANG).code("72931")
                .name("기타유가공품").build();
        given(adapter.registerAndReport(any(), any(), any()))
                .willReturn(new PushOutcome("SP-7", GrandTotalSend.OMITTED, category, true));

        ListingRegisterResponse response = service.register(CELL_ID);

        assertThat(response.getGrandTotalNotice()).isEqualTo("이 카테고리는 총 수량 없이 등록했습니다");
        ArgumentCaptor<PlatformCategory> categoryCaptor = ArgumentCaptor.forClass(PlatformCategory.class);
        verify(platformCategoryRepository).save(categoryCaptor.capture());
        assertThat(categoryCaptor.getValue().getId()).isEqualTo(9L);
        assertThat(categoryCaptor.getValue().isGrandTotalOmitted()).isTrue();
        ArgumentCaptor<ProductListing> cellCaptor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository).save(cellCaptor.capture());
        assertThat(cellCaptor.getValue().getGrandTotalSend()).isEqualTo(GrandTotalSend.OMITTED);
    }

    // FEATURE_2610_34 / D22 · D18: put back and passed → listing SENT, memory cleared, no notice line.
    @Test
    void register_passedAfterReAdding_clearsMemoryWithoutNotice() {
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell(ListingStatus.DRAFT, null)));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build()));
        stubAccountAndAdapter();
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        PlatformCategory category = PlatformCategory.builder().id(9L).platform(Platform.COUPANG).code("72931")
                .name("기타유가공품").grandTotalOmitted(true).build();
        given(adapter.registerAndReport(any(), any(), any()))
                .willReturn(new PushOutcome("SP-8", GrandTotalSend.SENT, category, false));

        ListingRegisterResponse response = service.register(CELL_ID);

        assertThat(response.getGrandTotalNotice()).isNull();
        ArgumentCaptor<PlatformCategory> categoryCaptor = ArgumentCaptor.forClass(PlatformCategory.class);
        verify(platformCategoryRepository).save(categoryCaptor.capture());
        assertThat(categoryCaptor.getValue().isGrandTotalOmitted()).isFalse();
    }

    // ---- 108/D4: updateRequest — single-cell forced re-review ----

    // 1: pushes via the adapter and marks the cell SUBMITTED + not dirty.
    @Test
    void updateRequest_pushesAndMarksSubmitted() {
        ProductListing cell = cell(ListingStatus.REJECTED, "SP-1").toBuilder().needsMarketSync(true).build();
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        stubAccountAndAdapter();
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build()));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));

        ListingRegisterResponse response = service.updateRequest(CELL_ID, null);

        assertThat(response.getStatus()).isEqualTo("SUBMITTED");
        assertThat(response.getPlatformProductId()).isEqualTo("SP-1");
        verify(adapter).updateAndReport(any(), any(), any(), any());

        ArgumentCaptor<ProductListing> captor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(ListingStatus.SUBMITTED);
        assertThat(captor.getValue().isNeedsMarketSync()).isFalse();
    }

    // FEATURE_2610_34 / D16 · D17: a revision stores the reported state on the listing and never touches the memory.
    @Test
    void updateRequest_storesReportedGrandTotalState() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SELLING, "SP-1").toBuilder()
                        .grandTotalSend(GrandTotalSend.OMITTED).build()));
        stubAccountAndAdapter();
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build()));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(adapter.updateAndReport(any(), any(), any(), any()))
                .willReturn(new PushOutcome(null, GrandTotalSend.SENT_CONFIRMED, null, false));

        ListingRegisterResponse response = service.updateRequest(CELL_ID, null);

        assertThat(response.getGrandTotalNotice()).isNull();
        ArgumentCaptor<ProductListing> captor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository).save(captor.capture());
        assertThat(captor.getValue().getGrandTotalSend()).isEqualTo(GrandTotalSend.SENT_CONFIRMED);
        verifyNoInteractions(platformCategoryRepository);
    }

    // 2: a DRAFT cell was never pushed → 400 and the adapter is never called.
    @Test
    void updateRequest_rejectsDraftCell() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.DRAFT, null)));

        assertThatThrownBy(() -> service.updateRequest(CELL_ID, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("미등록");
        verify(adapter, never()).updateAndReport(any(), any(), any(), any());
    }

    // 3: deactivated options that were APPROVED are reverted (they are dropped from the payload); active
    // APPROVED options keep their approval.
    @Test
    void updateRequest_revertsApprovedInactiveOption() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SELLING, "SP-1")));
        stubAccountAndAdapter();
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build()));
        ProductListingOption activeApproved = option().toBuilder()
                .id(50L).approvalStatus(OptionApprovalStatus.APPROVED).active(true).build();
        ProductListingOption inactiveApproved = option().toBuilder()
                .id(51L).approvalStatus(OptionApprovalStatus.APPROVED).active(false).build();
        given(productListingOptionRepository.findByProductListingId(CELL_ID))
                .willReturn(List.of(activeApproved, inactiveApproved));

        service.updateRequest(CELL_ID, null);

        ArgumentCaptor<ProductListingOption> captor = ArgumentCaptor.forClass(ProductListingOption.class);
        verify(productListingOptionRepository).save(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo(51L);
        assertThat(captor.getValue().getApprovalStatus()).isEqualTo(OptionApprovalStatus.NOT_APPROVED);
    }

    // 4: no status transition guard — a SELLING cell re-enters review too.
    @Test
    void updateRequest_allowsSellingCell() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SELLING, "SP-1")));
        stubAccountAndAdapter();
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build()));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));

        assertThat(service.updateRequest(CELL_ID, null).getStatus()).isEqualTo("SUBMITTED");
    }

    // (c) fetchStatus SELLING: matched option → market ids + APPROVED saved; status saved.
    @Test
    void fetchStatus_selling_syncsMatchedOptionApproved() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SUBMITTED, "SP-1")));
        stubAccountAndAdapter();
        given(adapter.fetchStatus(any(), any())).willReturn(new FetchResult(
                ListingStatus.SELLING, List.of(new FetchResult.OptionId("기본", "111", "222"))));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));

        service.fetchStatus(CELL_ID);

        ArgumentCaptor<ProductListingOption> optionCaptor = ArgumentCaptor.forClass(ProductListingOption.class);
        verify(productListingOptionRepository).save(optionCaptor.capture());
        assertThat(optionCaptor.getValue().getPlatformOptionId()).isEqualTo("111");
        assertThat(optionCaptor.getValue().getSellerProductItemId()).isEqualTo("222");
        assertThat(optionCaptor.getValue().getApprovalStatus()).isEqualTo(OptionApprovalStatus.APPROVED);

        ArgumentCaptor<ProductListing> cellCaptor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository).save(cellCaptor.capture());
        assertThat(cellCaptor.getValue().getStatus()).isEqualTo(ListingStatus.SELLING);
    }

    // fetchStatus while Coupang is still processing the product: 409 with Coupang's wording, nothing saved.
    @Test
    void fetchStatus_coupangStillProcessing_returnsConflictWithCoupangMessage() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SUBMITTED, "SP-1")));
        stubAccountAndAdapter();
        given(adapter.fetchStatus(any(), any())).willThrow(badRequest(
                "{\"code\":\"DEFAULT\",\"message\":\"상품 정보가 등록 또는 수정되고 있습니다. 잠시 후 다시 조회해 주시기 바랍니다. [9766698430]\"}"));

        assertThatThrownBy(() -> service.fetchStatus(CELL_ID))
                .isInstanceOf(BusinessException.class)
                .hasMessage("상품 정보가 등록 또는 수정되고 있습니다. 잠시 후 다시 조회해 주시기 바랍니다. [9766698430]")
                .satisfies(e -> assertThat(((BusinessException) e).getStatus()).isEqualTo(HttpStatus.CONFLICT));
        verify(productListingRepository, never()).save(any());
    }

    // fetchStatus with any other Coupang 400: rethrown unchanged.
    @Test
    void fetchStatus_otherCoupangBadRequest_rethrownUnchanged() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SUBMITTED, "SP-1")));
        stubAccountAndAdapter();
        HttpClientErrorException other = badRequest("{\"code\":\"ERROR\",\"message\":\"잘못된 요청\"}");
        given(adapter.fetchStatus(any(), any())).willThrow(other);

        assertThatThrownBy(() -> service.fetchStatus(CELL_ID)).isSameAs(other);
    }

    private static HttpClientErrorException badRequest(String body) {
        return HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "Bad Request", new HttpHeaders(),
                body.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }

    // (d) fetchStatus REJECTED: status saved, options untouched.
    @Test
    void fetchStatus_rejected_savesStatusOptionsUntouched() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SUBMITTED, "SP-1")));
        stubAccountAndAdapter();
        given(adapter.fetchStatus(any(), any())).willReturn(new FetchResult(ListingStatus.REJECTED, List.of()));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));

        service.fetchStatus(CELL_ID);

        ArgumentCaptor<ProductListing> cellCaptor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository).save(cellCaptor.capture());
        assertThat(cellCaptor.getValue().getStatus()).isEqualTo(ListingStatus.REJECTED);
        verify(productListingOptionRepository, never()).save(any());   // NOT_APPROVED kept
    }

    // (e) syncApprovals: 2 pending → each fetchStatus; 1 throws → others proceed, failed counted.
    @Test
    void syncApprovals_isolatesPerListingFailure() {
        ProductListing ok = ProductListing.builder().id(1L).platform(Platform.COUPANG).name("ok")
                .seller(Seller.builder().id(SELLER_ID).build())
                .status(ListingStatus.SUBMITTED).platformProductId("SP-1").build();
        ProductListing boom = ProductListing.builder().id(2L).platform(Platform.COUPANG).name("boom")
                .seller(Seller.builder().id(SELLER_ID).build())
                .status(ListingStatus.SUBMITTED).platformProductId("SP-2").build();
        given(productListingRepository.findPendingApproval()).willReturn(List.of(ok, boom));
        given(productListingRepository.findScopedById(1L)).willReturn(Optional.of(ok));
        given(productListingRepository.findScopedById(2L)).willReturn(Optional.of(boom));
        lenient().when(marketplaceAccountRepository.findBySeller_IdAndPlatform(eq(SELLER_ID), any()))
                .thenReturn(Optional.of(account()));
        given(resolver.resolve(Platform.COUPANG)).willReturn(adapter);
        given(adapter.fetchStatus(eq(ok), any())).willReturn(new FetchResult(ListingStatus.SELLING, List.of()));
        given(adapter.fetchStatus(eq(boom), any())).willThrow(new RuntimeException("coupang 500"));
        lenient().when(productListingOptionRepository.findByProductListingId(1L)).thenReturn(List.of());

        ListingSyncResponse response = service.syncApprovals();

        assertThat(response.getSwept()).isEqualTo(2);
        assertThat(response.getPromotedToSelling()).isEqualTo(1);
        assertThat(response.getFailed()).isEqualTo(1);
    }


    // (g) 2609_74/D9: a rejected refresh carries the review reason read on demand.
    @Test
    void fetchStatus_rejected_returnsReviewNote() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SUBMITTED, "SP-1")));
        stubAccountAndAdapter();
        given(adapter.fetchStatus(any(), any()))
                .willReturn(new FetchResult(ListingStatus.REJECTED, List.of(), "승인반려"));
        given(adapter.fetchReviewNote(any(), any(), eq("승인반려"))).willReturn(ReviewNote.found("고시 누락"));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));

        ListingStatusResponse response = service.fetchStatus(CELL_ID);

        assertThat(response.getReviewNote()).isEqualTo("고시 누락");
        assertThat(response.getReviewNoteState()).isEqualTo("FOUND");
        assertThat(response.getStatus()).isEqualTo("REJECTED");
    }

    // (h) 2609_74/D19: a failed reason lookup never fails the refresh — the status is still saved.
    @Test
    void fetchStatus_reviewNoteLookupFails_stillReturnsStatus() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SUBMITTED, "SP-1")));
        stubAccountAndAdapter();
        given(adapter.fetchStatus(any(), any()))
                .willReturn(new FetchResult(ListingStatus.REJECTED, List.of(), "승인반려"));
        given(adapter.fetchReviewNote(any(), any(), any())).willThrow(new IllegalStateException("boom"));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));

        ListingStatusResponse response = service.fetchStatus(CELL_ID);

        assertThat(response.getStatus()).isEqualTo("REJECTED");
        assertThat(response.getReviewNoteState()).isEqualTo("FAILED");
        assertThat(response.getReviewNote()).isNull();
        ArgumentCaptor<ProductListing> cellCaptor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository).save(cellCaptor.capture());
        assertThat(cellCaptor.getValue().getStatus()).isEqualTo(ListingStatus.REJECTED);
    }

    // (i) 2609_74: a status the adapter does not look up leaves both fields null.
    @Test
    void fetchStatus_noReviewNote_leavesBothFieldsNull() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SUBMITTED, "SP-1")));
        stubAccountAndAdapter();
        given(adapter.fetchStatus(any(), any())).willReturn(new FetchResult(
                ListingStatus.SELLING, List.of(new FetchResult.OptionId("기본", "111", "222"))));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));

        ListingStatusResponse response = service.fetchStatus(CELL_ID);

        assertThat(response.getReviewNote()).isNull();
        assertThat(response.getReviewNoteState()).isNull();
    }

    // (j) 2609_74: the sweep refreshes only — it never looks a review reason up.
    @Test
    void syncApprovals_neverLooksUpReviewNote() {
        ProductListing ok = ProductListing.builder().id(1L).platform(Platform.COUPANG).name("ok")
                .seller(Seller.builder().id(SELLER_ID).build())
                .status(ListingStatus.SUBMITTED).platformProductId("SP-1").build();
        ProductListing boom = ProductListing.builder().id(2L).platform(Platform.COUPANG).name("boom")
                .seller(Seller.builder().id(SELLER_ID).build())
                .status(ListingStatus.SUBMITTED).platformProductId("SP-2").build();
        given(productListingRepository.findPendingApproval()).willReturn(List.of(ok, boom));
        given(productListingRepository.findScopedById(1L)).willReturn(Optional.of(ok));
        given(productListingRepository.findScopedById(2L)).willReturn(Optional.of(boom));
        lenient().when(marketplaceAccountRepository.findBySeller_IdAndPlatform(eq(SELLER_ID), any()))
                .thenReturn(Optional.of(account()));
        given(resolver.resolve(Platform.COUPANG)).willReturn(adapter);
        given(adapter.fetchStatus(eq(ok), any())).willReturn(new FetchResult(ListingStatus.SELLING, List.of()));
        given(adapter.fetchStatus(eq(boom), any())).willThrow(new RuntimeException("coupang 500"));
        lenient().when(productListingOptionRepository.findByProductListingId(1L)).thenReturn(List.of());

        service.syncApprovals();

        verify(adapter, never()).fetchReviewNote(any(), any(), any());
    }

    // (f) 2609_39/D19 ③: 식별자를 <b>처음</b> 받는 옵션만 market_price 를 얻는다. 이미 식별자가 있던 옵션은
    //     재동기화일 뿐 가격을 보낸 적이 없으므로 그대로 둔다(089 이후 등록분이 「아직 안 밀림」으로 쌓이는 것을 막는다).
    @Test
    void testApprovalSyncRecordsMarketPriceOnFirstIdentifier() {
        ProductListingOption fresh = option();                                     // platformOptionId == null
        ProductListingOption resynced = ProductListingOption.builder().id(51L).optionName("추가")
                .sellingPrice(new BigDecimal("9000")).platformOptionId("333").build();
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SUBMITTED, "SP-1")));
        stubAccountAndAdapter();
        given(adapter.fetchStatus(any(), any())).willReturn(new FetchResult(ListingStatus.SELLING, List.of(
                new FetchResult.OptionId("기본", "111", "222"),
                new FetchResult.OptionId("추가", "333", "444"))));
        given(productListingOptionRepository.findByProductListingId(CELL_ID))
                .willReturn(List.of(fresh, resynced));

        service.fetchStatus(CELL_ID);

        ArgumentCaptor<ProductListingOption> captor = ArgumentCaptor.forClass(ProductListingOption.class);
        verify(productListingOptionRepository, times(2)).save(captor.capture());
        ProductListingOption savedFresh = captor.getAllValues().stream()
                .filter(o -> o.getId().equals(50L)).findFirst().orElseThrow();
        ProductListingOption savedResynced = captor.getAllValues().stream()
                .filter(o -> o.getId().equals(51L)).findFirst().orElseThrow();
        assertThat(savedFresh.getMarketPrice()).isEqualByComparingTo("6000");   // 등록 payload 로 나간 가격
        assertThat(savedFresh.getMarketPriceAt()).isNotNull();
        assertThat(savedResynced.getMarketPrice()).isNull();
        assertThat(savedResynced.getMarketPriceAt()).isNull();
    }

    // ---- FEATURE_2610_27 / D13 ① · D17 · D28: market price read on refresh ----

    @Test
    void fetchStatus_readsMarketPricesAfterIdSync_thenApplies() {
        ProductListing cell = cell(ListingStatus.SUBMITTED, "SP-1");
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell));
        stubAccountAndAdapter();
        FetchResult fetched = new FetchResult(ListingStatus.SELLING, List.of(new FetchResult.OptionId("기본", "111", "222")));
        given(adapter.fetchStatus(any(), any())).willReturn(fetched);
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        MarketPrices prices = new MarketPrices(java.util.Map.of(50L,
                new MarketPrices.OptionPrice(new BigDecimal("6500"), null)));
        given(adapter.readMarketPrices(eq(cell), any(), eq(fetched))).willReturn(prices);

        service.fetchStatus(CELL_ID);

        InOrder order = inOrder(productListingOptionRepository, adapter, marketPriceApplier);
        order.verify(productListingOptionRepository).save(any(ProductListingOption.class));
        order.verify(adapter).readMarketPrices(eq(cell), any(), eq(fetched));
        order.verify(marketPriceApplier).apply(cell, prices);
    }

    @Test
    void fetchStatus_marketPriceReadFails_statusStillSaved_nothingApplied() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SUBMITTED, "SP-1")));
        stubAccountAndAdapter();
        given(adapter.fetchStatus(any(), any())).willReturn(new FetchResult(ListingStatus.SELLING, List.of()));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(adapter.readMarketPrices(any(), any(), any())).willThrow(new IllegalStateException("boom"));

        ListingStatusResponse response = service.fetchStatus(CELL_ID);

        assertThat(response.getStatus()).isEqualTo("SELLING");
        verify(productListingRepository).save(any(ProductListing.class));
        verifyNoInteractions(marketPriceApplier);
    }

    @Test
    void fetchStatus_esmFirstIdentifier_recordsAuctionMarketPriceToo() {
        ProductListing esmCell = cell(ListingStatus.SUBMITTED, "G-1").toBuilder().platform(Platform.ESM).build();
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(esmCell));
        given(marketplaceAccountRepository.findBySeller_IdAndPlatform(eq(SELLER_ID), eq(Platform.ESM)))
                .willReturn(Optional.of(account()));
        given(resolver.resolve(Platform.ESM)).willReturn(adapter);
        given(adapter.fetchStatus(any(), any())).willReturn(new FetchResult(
                ListingStatus.SELLING, List.of(new FetchResult.OptionId("기본", "50", null))));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(
                option().toBuilder().auctionSellingPrice(new BigDecimal("6300")).build()));

        service.fetchStatus(CELL_ID);

        ArgumentCaptor<ProductListingOption> captor = ArgumentCaptor.forClass(ProductListingOption.class);
        verify(productListingOptionRepository).save(captor.capture());
        assertThat(captor.getValue().getMarketPrice()).isEqualByComparingTo("6000");
        assertThat(captor.getValue().getAuctionMarketPrice()).isEqualByComparingTo("6300");
    }

    // ---- 2609_74/D13: market option list + manual link ----

    private ImportedProduct marketProduct() {
        return new ImportedProduct("상품", "C-1", ListingStatus.SELLING, List.of(), List.of(
                new ImportedProduct.Option("59g 6개", "V-1", "S-1", new BigDecimal("12900"), null, null),
                new ImportedProduct.Option("59g 12개", "V-2", "S-2", new BigDecimal("23900"), null, null)));
    }

    private void givenMarketCell(List<ProductListingOption> options) {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SELLING, "SP-1")));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(options);
        stubAccountAndAdapter();
        given(adapter.fetchProduct(eq("SP-1"), any())).willReturn(marketProduct());
    }

    private void givenCellAndOptions(List<ProductListingOption> options) {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SELLING, "SP-1")));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(options);
    }

    @Test
    void linkMarketOption_optionWithoutId_storesIdAndApproval() {
        givenMarketCell(List.of(option()));
        given(productListingOptionRepository.save(any())).willAnswer(inv -> inv.getArgument(0));

        ListingStatusResponse.OptionStatus result = service.linkMarketOption(CELL_ID, 50L, "V-1");

        ArgumentCaptor<ProductListingOption> captor = ArgumentCaptor.forClass(ProductListingOption.class);
        verify(productListingOptionRepository).save(captor.capture());
        ProductListingOption saved = captor.getValue();
        assertThat(saved.getPlatformOptionId()).isEqualTo("V-1");
        assertThat(saved.getSellerProductItemId()).isEqualTo("S-1");
        assertThat(saved.getApprovalStatus()).isEqualTo(OptionApprovalStatus.APPROVED);
        assertThat(saved.getMarketPrice()).isEqualByComparingTo("12900");
        // 🔴 Linking must never overwrite our selling price or option name with the market's values.
        assertThat(saved.getSellingPrice()).isEqualByComparingTo("6000");
        assertThat(saved.getOptionName()).isEqualTo("기본");
        assertThat(result.getPlatformOptionId()).isEqualTo("V-1");
    }

    @Test
    void linkMarketOption_optionAlreadyIdentified_throws() {
        givenCellAndOptions(List.of(option().toBuilder().platformOptionId("V-9").build()));

        assertThatThrownBy(() -> service.linkMarketOption(CELL_ID, 50L, "V-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("이미 쿠팡 옵션과 연결된 옵션입니다");
        verify(productListingOptionRepository, never()).save(any());
        verify(adapter, never()).fetchProduct(any(), any());
    }

    @Test
    void linkMarketOption_idHeldByAnotherOption_throws() {
        ProductListingOption other = ProductListingOption.builder().id(51L).optionName("다른")
                .platformOptionId("V-1").build();
        givenCellAndOptions(List.of(option(), other));

        assertThatThrownBy(() -> service.linkMarketOption(CELL_ID, 50L, "V-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("다른 옵션이 이미 사용 중인 쿠팡 옵션입니다");
        verify(productListingOptionRepository, never()).save(any());
    }

    @Test
    void linkMarketOption_idNotOnMarket_throws() {
        givenMarketCell(List.of(option()));

        assertThatThrownBy(() -> service.linkMarketOption(CELL_ID, 50L, "V-404"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("쿠팡에 없는 옵션입니다");
        verify(productListingOptionRepository, never()).save(any());
    }

    @Test
    void linkMarketOption_draftCell_throws() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.DRAFT, null)));

        assertThatThrownBy(() -> service.linkMarketOption(CELL_ID, 50L, "V-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("미등록");
        verifyNoInteractions(adapter);
    }

    @Test
    void listMarketOptions_marksOptionsAlreadyLinked() {
        givenMarketCell(List.of(ProductListingOption.builder().id(50L).optionName("12개")
                .platformOptionId("V-2").build()));

        List<MarketOptionResponse> result = service.listMarketOptions(CELL_ID);

        assertThat(result).hasSize(2);
        MarketOptionResponse first = result.stream().filter(r -> "V-1".equals(r.getVendorItemId())).findFirst().orElseThrow();
        MarketOptionResponse second = result.stream().filter(r -> "V-2".equals(r.getVendorItemId())).findFirst().orElseThrow();
        assertThat(first.getLinkedOptionId()).isNull();
        assertThat(first.getSalePrice()).isEqualByComparingTo("12900");
        assertThat(second.getLinkedOptionId()).isEqualTo(50L);
        assertThat(second.getLinkedOptionName()).isEqualTo("12개");
        verify(productListingOptionRepository, never()).save(any());
    }

    // ---- FEATURE_2610_36: the Coupang bundle type the listing has on the market ----

    // D10 ①: a registration stores the bundle type the adapter reports.
    @Test
    void register_storesReportedBundleType() {
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(cell(ListingStatus.DRAFT, null)));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build()));
        stubAccountAndAdapter();
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(adapter.registerAndReport(any(), any(), any()))
                .willReturn(new PushOutcome("SP-9", null, null, false, "AB"));

        service.register(CELL_ID);

        ArgumentCaptor<ProductListing> captor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository).save(captor.capture());
        assertThat(captor.getValue().getMarketBundleType()).isEqualTo("AB");
    }

    // D11: a revision stores the bundle type the adapter read for a listing that did not know it.
    @Test
    void updateRequest_storesBundleTypeReadByTheAdapter() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SELLING, "SP-1")));
        stubAccountAndAdapter();
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build()));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));
        given(adapter.updateAndReport(any(), any(), any(), any()))
                .willReturn(new PushOutcome(null, null, null, false, "SINGLE"));

        service.updateRequest(CELL_ID, null);

        ArgumentCaptor<ProductListing> captor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository).save(captor.capture());
        assertThat(captor.getValue().getMarketBundleType()).isEqualTo("SINGLE");
    }

    // D10 ③: the status read overwrites the stored bundle type with the one it returned.
    @Test
    void fetchStatus_overwritesBundleTypeFromTheRead() {
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(
                cell(ListingStatus.SUBMITTED, "SP-1").toBuilder().marketBundleType("SINGLE").build()));
        stubAccountAndAdapter();
        given(adapter.fetchStatus(any(), any())).willReturn(
                new FetchResult(ListingStatus.REJECTED, List.of(), null, null, "AB"));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));

        service.fetchStatus(CELL_ID);

        ArgumentCaptor<ProductListing> captor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository).save(captor.capture());
        assertThat(captor.getValue().getMarketBundleType()).isEqualTo("AB");
    }

    // D10 ③: a read without a bundle type keeps the stored one.
    @Test
    void fetchStatus_readWithoutBundleType_keepsStoredOne() {
        given(productListingRepository.findScopedById(CELL_ID)).willReturn(Optional.of(
                cell(ListingStatus.SUBMITTED, "SP-1").toBuilder().marketBundleType("AB").build()));
        stubAccountAndAdapter();
        given(adapter.fetchStatus(any(), any())).willReturn(new FetchResult(ListingStatus.REJECTED, List.of()));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(List.of(option()));

        service.fetchStatus(CELL_ID);

        ArgumentCaptor<ProductListing> captor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository).save(captor.capture());
        assertThat(captor.getValue().getMarketBundleType()).isEqualTo("AB");
    }

    // ---- FEATURE_2611_25: [수정 요청] body · compare preview · no revert on Coupang (D23) · option on/off (D31) ----

    private void givenRegisteredCellWithGen(List<ProductListingOption> options) {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SELLING, "SP-1")));
        given(generatedProductDataRepository.findByProductListingId(CELL_ID))
                .willReturn(Optional.of(GeneratedProductData.builder().thumbnailUrl("t").detailHtml("d").build()));
        given(productListingOptionRepository.findByProductListingId(CELL_ID)).willReturn(options);
    }

    // D21 · D31: the body picks reach the adapter as they are.
    @Test
    void updateRequest_bodyPicks_passedToAdapter() {
        givenRegisteredCellWithGen(List.of(option()));
        stubAccountAndAdapter();

        service.updateRequest(CELL_ID, new ListingUpdateSelectionRequest(List.of(DISPLAY_NAME), List.of()));

        ArgumentCaptor<ListingUpdateSelection> captor = ArgumentCaptor.forClass(ListingUpdateSelection.class);
        verify(adapter).updateAndReport(any(), any(), any(), captor.capture());
        assertThat(captor.getValue().overwrite()).containsExactly(DISPLAY_NAME);
        assertThat(captor.getValue().defaultOptions()).isFalse();
        assertThat(captor.getValue().addOptionIds()).isEmpty();
        assertThat(captor.getValue().skipWhenUnchanged()).isFalse();
        assertThat(captor.getValue().savesOptionChoice()).isTrue();
    }

    // D9 · R3: no body = the batch items and every option line active now.
    @Test
    void updateRequest_noBody_usesBatchItemsAndAllNewOptions() {
        givenRegisteredCellWithGen(List.of(option()));
        stubAccountAndAdapter();

        service.updateRequest(CELL_ID, null);

        ArgumentCaptor<ListingUpdateSelection> captor = ArgumentCaptor.forClass(ListingUpdateSelection.class);
        verify(adapter).updateAndReport(any(), any(), any(), captor.capture());
        assertThat(captor.getValue().overwrite()).isEqualTo(ListingUpdateItem.BATCH_DEFAULT);
        assertThat(captor.getValue().defaultOptions()).isTrue();
        assertThat(captor.getValue().skipWhenUnchanged()).isFalse();
        assertThat(captor.getValue().savesOptionChoice()).isTrue();
    }

    // D23: a market that keeps inactive options (Coupang) → no revert, the cell still goes to SUBMITTED.
    @Test
    void updateRequest_marketKeepsInactiveOptions_noRevert() {
        ProductListingOption activeApproved = option().toBuilder()
                .id(50L).approvalStatus(OptionApprovalStatus.APPROVED).active(true).build();
        ProductListingOption inactiveApproved = option().toBuilder()
                .id(51L).approvalStatus(OptionApprovalStatus.APPROVED).active(false).build();
        givenRegisteredCellWithGen(List.of(activeApproved, inactiveApproved));
        stubAccountAndAdapter();
        given(adapter.keepsInactiveOptionsOnUpdate()).willReturn(true);

        service.updateRequest(CELL_ID, null);

        verify(productListingOptionRepository, never()).save(any());
        ArgumentCaptor<ProductListing> captor = ArgumentCaptor.forClass(ProductListing.class);
        verify(productListingRepository).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(ListingStatus.SUBMITTED);
    }

    // D3 · D14: the preview is the adapter's, nothing is stored or sent.
    @Test
    void previewUpdateRequest_returnsAdapterPreview() {
        givenRegisteredCellWithGen(List.of(option()));
        stubAccountAndAdapter();
        given(adapter.comparesBeforeUpdate()).willReturn(true);
        ListingUpdatePreviewResponse preview =
                new ListingUpdatePreviewResponse(100L, List.of(), false, false, List.of());
        given(adapter.previewUpdate(any(), any(), any())).willReturn(preview);

        ListingUpdatePreviewResponse response = service.previewUpdateRequest(CELL_ID);

        assertThat(response).isSameAs(preview);
        verify(productListingRepository, never()).save(any());
        verify(adapter, never()).updateAndReport(any(), any(), any(), any());
    }

    // D12 · R2: a market that does not compare before an update → 400 before any read.
    @Test
    void previewUpdateRequest_marketWithoutCompare_throws400() {
        given(productListingRepository.findScopedById(CELL_ID))
                .willReturn(Optional.of(cell(ListingStatus.SELLING, "SP-1")));
        given(resolver.resolve(Platform.COUPANG)).willReturn(adapter);
        given(adapter.comparesBeforeUpdate()).willReturn(false);

        assertThatThrownBy(() -> service.previewUpdateRequest(CELL_ID))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("COUPANG 수정 비교 미지원");
        verify(adapter, never()).previewUpdate(any(), any(), any());
    }

    // D31 · R12: a passed revision stores the on/off the adapter reported for the shown option lines.
    @Test
    void updateRequest_savesReportedOptionChoice() {
        ProductListingOption added = ProductListingOption.builder().id(51L).optionName("추가")
                .sellingPrice(new BigDecimal("6000")).active(false).build();
        givenRegisteredCellWithGen(List.of(option(), added));
        stubAccountAndAdapter();
        given(adapter.keepsInactiveOptionsOnUpdate()).willReturn(true);
        given(adapter.updateAndReport(any(), any(), any(), any()))
                .willReturn(new PushOutcome(null, null, null, false, null, false, Map.of(50L, false, 51L, true)));

        service.updateRequest(CELL_ID, new ListingUpdateSelectionRequest(List.of(), List.of(51L)));

        ArgumentCaptor<ProductListingOption> captor = ArgumentCaptor.forClass(ProductListingOption.class);
        verify(productListingOptionRepository, times(2)).save(captor.capture());
        assertThat(captor.getAllValues())
                .extracting(ProductListingOption::getId, ProductListingOption::getActive)
                .containsExactlyInAnyOrder(
                        tuple(50L, false),
                        tuple(51L, true));
    }

    // D31: a rejected revision stores nothing.
    @Test
    void updateRequest_rejected_savesNoOptionChoice() {
        ProductListingOption added = ProductListingOption.builder().id(51L).optionName("추가")
                .sellingPrice(new BigDecimal("6000")).active(false).build();
        givenRegisteredCellWithGen(List.of(option(), added));
        stubAccountAndAdapter();
        lenient().when(adapter.keepsInactiveOptionsOnUpdate()).thenReturn(true);
        given(adapter.updateAndReport(any(), any(), any(), any()))
                .willThrow(new IllegalArgumentException("쿠팡이 상품 수정을 거부했습니다: 거절"));

        assertThatThrownBy(() -> service.updateRequest(CELL_ID,
                new ListingUpdateSelectionRequest(List.of(), List.of(51L))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("쿠팡이 상품 수정을 거부했습니다: 거절");
        verify(productListingOptionRepository, never()).save(any());
        verify(productListingRepository, never()).save(any());
    }
}
