package com.pms.service;

import com.pms.domain.PriceChangeReason;
import com.pms.domain.Product;
import com.pms.domain.ProductPurchasePlace;
import com.pms.domain.PurchasePlace;
import com.pms.dto.request.CreateProductRequest;
import com.pms.dto.request.UpdateProductRequest;
import com.pms.dto.response.ProductResponse;
import com.pms.dto.response.ProductStockSumView;
import com.pms.dto.response.ProductUsageResponse;
import com.pms.dto.response.PurchasePlaceRef;
import com.pms.exception.ProductInUseException;
import com.pms.fixture.ProductTestFixture;
import com.pms.repository.ProductPurchasePlaceRepository;
import com.pms.repository.ProductRepository;
import com.pms.repository.PurchasePlaceRepository;
import com.pms.repository.StockMovementRepository;
import com.pms.service.price.PriceHistoryRecorder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.doThrow;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * ProductServiceTest - Unit tests for ProductService.create()
 *
 * TDD Phase 2-1: Unit Tests - Red-Green Cycles
 * Tests only the create() method using Mockito to mock ProductRepository
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("ProductServiceImpl - Unit Tests (create method only)")
public class ProductServiceTest {

    @Mock
    private ProductRepository productRepository;

    @Mock
    private PriceHistoryRecorder priceHistoryRecorder;

    @Mock
    private ProductUsageService productUsageService;

    // FEATURE_2609_76 — without these two mocks @InjectMocks passes null and every path that reads or writes
    // purchase places NPEs. Unstubbed, they return empty lists = "no purchase places".
    @Mock
    private PurchasePlaceRepository purchasePlaceRepository;

    @Mock
    private ProductPurchasePlaceRepository productPurchasePlaceRepository;

    // FEATURE_2612_14 — the product list reads the stock sums; unstubbed it returns an empty list = 0.
    @Mock
    private StockMovementRepository stockMovementRepository;

    @InjectMocks
    private ProductServiceImpl productService;

    /** No master / no listing option links → the delete guard lets the soft delete through. */
    private void givenDeletable(Long productId) {
        when(productUsageService.getUsage(productId)).thenReturn(usage(productId, true, java.util.List.of()));
    }

    private ProductUsageResponse usage(Long productId, boolean deletable, java.util.List<String> blockers) {
        return new ProductUsageResponse(
                productId,
                java.util.List.of(),
                java.util.List.of(),
                new ProductUsageResponse.HistoryCounts(0, 0, 0, 0, 0, 0),
                deletable,
                blockers);
    }

    // ==================== Phase 2-1 Iteration 1: testCreateProduct_Success ====================

    /**
     * Test: Create product with valid request → success
     *
     * Scenario: Valid CreateProductRequest with all required fields
     * Expected:
     *   - Product saved to repository
     *   - ProductResponse returned with all fields populated
     *   - active field set to true
     */
    @Test
    @DisplayName("Should create product with valid request - returns ProductResponse")
    public void testCreateProduct_Success() {
        // Given
        CreateProductRequest request = ProductTestFixture.createProductRequest();
        Product savedProduct = ProductTestFixture.createProduct(1L);

        when(productRepository.save(any(Product.class))).thenReturn(savedProduct);

        // When
        ProductResponse response = productService.create(request);

        // Then - Verify response is not null and contains expected data
        assertThat(response).isNotNull();
        assertThat(response.getId()).isEqualTo(1L);
        assertThat(response.getBrand()).isEqualTo("Samsung");
        assertThat(response.getPrice()).isEqualTo(new BigDecimal("999.99"));
        assertThat(response.getActive()).isTrue();
        assertThat(response.getProductName()).isEqualTo("Galaxy S21");
        assertThat(response.getNetContentUnit()).isEqualTo("KG");

        // Verify repository.save() was called exactly once
        verify(productRepository, times(1)).save(any(Product.class));
    }

    // ==================== Phase 2-1 Iteration 2: testCreateProduct_PriceZero_ThrowsException ====================

    /**
     * Test: Attempt to create product with price = 0 → throws exception
     *
     * Scenario: CreateProductRequest with price = 0 (invalid)
     * Expected:
     *   - IllegalArgumentException thrown
     *   - Exception message = "Price must be positive"
     *   - repository.save() NOT called
     */
    @Test
    @DisplayName("Should throw exception when price equals zero")
    public void testCreateProduct_PriceZero_ThrowsException() {
        // Given
        CreateProductRequest request = ProductTestFixture.requestWithZeroPrice();

        // When & Then - Verify exception is thrown with correct message
        assertThatThrownBy(() -> productService.create(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Price must be positive");

        // Verify repository.save() was never called
        verify(productRepository, never()).save(any(Product.class));
    }

    // ==================== Phase 2-1 Iteration 3: testCreateProduct_PriceNegative_ThrowsException ====================

    /**
     * Test: Attempt to create product with negative price → throws exception
     *
     * Scenario: CreateProductRequest with price = -50 (invalid)
     * Expected:
     *   - IllegalArgumentException thrown
     *   - Exception message = "Price must be positive"
     *   - repository.save() NOT called
     */
    @Test
    @DisplayName("Should throw exception when price is negative")
    public void testCreateProduct_PriceNegative_ThrowsException() {
        // Given
        CreateProductRequest request = ProductTestFixture.requestWithNegativePrice();

        // When & Then - Verify exception is thrown with correct message
        assertThatThrownBy(() -> productService.create(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Price must be positive");

        // Verify repository.save() was never called
        verify(productRepository, never()).save(any(Product.class));
    }

    // ==================== Phase 2-1 Iteration 4: testCreateProduct_PriceValid_Succeeds ====================

    /**
     * Test: Create product with valid positive price → success
     *
     * Scenario: CreateProductRequest with price = 99.99 (valid)
     * Expected:
     *   - Product created successfully
     *   - repository.save() called once
     *   - ProductResponse returned
     */
    @Test
    @DisplayName("Should succeed when price is valid (positive)")
    public void testCreateProduct_PriceValid_Succeeds() {
        // Given
        CreateProductRequest request = ProductTestFixture.requestWithPrice(new BigDecimal("99.99"));
        Product savedProduct = ProductTestFixture.createProduct(1L);

        when(productRepository.save(any(Product.class))).thenReturn(savedProduct);

        // When
        ProductResponse response = productService.create(request);

        // Then - Verify response is returned and repository was called
        assertThat(response).isNotNull();
        assertThat(response.getPrice()).isEqualTo(new BigDecimal("999.99"));

        verify(productRepository, times(1)).save(any(Product.class));
    }

    // ==================== Phase 2-1 Iteration 5: testCreateProduct_ValidUnits_Pass ====================

    /**
     * Test: Create product with each valid unit → success
     *
     * Scenario: CreateProductRequest with unit in [KG, G, L, ML]
     * Expected:
     *   - All should succeed
     *   - Product created for each unit
     *   - repository.save() called for each
     */
    @ParameterizedTest
    @ValueSource(strings = {"KG", "G", "L", "ML"})
    @DisplayName("Should succeed with valid units: KG, G, L, ML")
    public void testCreateProduct_ValidUnits_Pass(String unit) {
        // Given
        CreateProductRequest request = ProductTestFixture.requestWithUnit(unit);
        Product savedProduct = ProductTestFixture.createProduct(1L);

        when(productRepository.save(any(Product.class))).thenReturn(savedProduct);

        // When
        ProductResponse response = productService.create(request);

        // Then - Verify response is returned
        assertThat(response).isNotNull();
        verify(productRepository, times(1)).save(any(Product.class));
    }

    // ==================== Phase 2-1 Iteration 6: testCreateProduct_InvalidUnit_ThrowsException ====================

    /**
     * Test: Attempt to create product with invalid unit → throws exception
     *
     * Scenario: CreateProductRequest with unit = "INVALID"
     * Expected:
     *   - IllegalArgumentException thrown
     *   - Exception message = "netContentUnit must be one of: KG, G, L, ML"
     *   - repository.save() NOT called
     */
    @Test
    @DisplayName("Should throw exception when unit is invalid")
    public void testCreateProduct_InvalidUnit_ThrowsException() {
        // Given
        CreateProductRequest request = ProductTestFixture.requestWithInvalidUnit();

        // When & Then - Verify exception is thrown with correct message
        assertThatThrownBy(() -> productService.create(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("netContentUnit must be one of: KG, G, L, ML");

        // Verify repository.save() was never called
        verify(productRepository, never()).save(any(Product.class));
    }

    // ==================== Phase 2-1 Iteration 7: testCreateProduct_SetsActiveToTrue ====================

    /**
     * Test: New product always has active = true
     *
     * Scenario: Create product with valid request
     * Expected:
     *   - Saved product has active field set to true
     *   - Response.active = true
     */
    @Test
    @DisplayName("Should set active field to true for new product")
    public void testCreateProduct_SetsActiveToTrue() {
        // Given
        CreateProductRequest request = ProductTestFixture.createProductRequest();
        Product savedProduct = ProductTestFixture.createProduct(1L);

        when(productRepository.save(any(Product.class))).thenReturn(savedProduct);

        // When
        ProductResponse response = productService.create(request);

        // Then - Verify active is true
        assertThat(response.getActive()).isTrue();
        verify(productRepository, times(1)).save(any(Product.class));
    }

    // ==================== Phase 2-1 Iteration 8: testCreateProduct_MapsAllFields ====================

    /**
     * Test: Request → Product entity → Response mapping
     *
     * Scenario: Verify all fields are correctly mapped through builder pattern
     * Expected:
     *   - All request fields present in response
     *   - createdDate and modifiedDate mapped from entity
     */
    @Test
    @DisplayName("Should map all fields from request through entity to response")
    public void testCreateProduct_MapsAllFields() {
        // Given
        CreateProductRequest request = ProductTestFixture.createProductRequest();
        Product savedProduct = ProductTestFixture.createProduct(1L);

        when(productRepository.save(any(Product.class))).thenReturn(savedProduct);

        // When
        ProductResponse response = productService.create(request);

        // Then - Verify all fields are mapped
        assertThat(response.getId()).isEqualTo(1L);
        assertThat(response.getBarcodeId()).isEqualTo(request.getBarcodeId());
        assertThat(response.getBrand()).isEqualTo(request.getBrand());
        assertThat(response.getPrice()).isEqualTo(request.getPrice());
        assertThat(response.getProductName()).isEqualTo(request.getProductName());
        assertThat(response.getNetContentUnit()).isEqualTo(request.getNetContentUnit());
        assertThat(response.getPackageHeight()).isEqualTo(request.getPackageHeight());
        assertThat(response.getPackageLength()).isEqualTo(request.getPackageLength());
        assertThat(response.getPackageWidth()).isEqualTo(request.getPackageWidth());
        assertThat(response.getNetContent()).isEqualTo(request.getNetContent());
        assertThat(response.getDescription()).isEqualTo(request.getDescription());
        assertThat(response.getActive()).isTrue();
        assertThat(response.getCreatedDate()).isNotNull();
        assertThat(response.getModifiedDate()).isNotNull();
    }

    // ==================== Phase 2-1 Iteration 9: testCreateProduct_InvalidUnits_Fail ====================

    /**
     * Test: Create product with various invalid units → all throw exception
     *
     * Scenario: CreateProductRequest with invalid units (INVALID, KGS, GRAM, LITER, etc.)
     * Expected:
     *   - All throw IllegalArgumentException
     */
    @ParameterizedTest
    // Empty/blank units are NOT tested here: with a netContent present they hit the
    // "netContentUnit is required when netContent is provided" branch, a different validation path.
    @ValueSource(strings = {"INVALID", "KGS", "GRAM", "LITER", "ML2"})
    @DisplayName("Should throw exception for all invalid units")
    public void testCreateProduct_InvalidUnits_Fail(String invalidUnit) {
        // Given
        CreateProductRequest request = ProductTestFixture.requestWithUnit(invalidUnit);

        // When & Then - Verify exception is thrown
        assertThatThrownBy(() -> productService.create(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("netContentUnit must be one of: KG, G, L, ML");

        verify(productRepository, never()).save(any(Product.class));
    }

    // ==================== Phase 2-1 Iteration 10: testCreateProduct_RepositoryException ====================

    /**
     * Test: Repository throws exception → exception propagates
     *
     * Scenario: Valid request but repository.save() throws RuntimeException
     * Expected:
     *   - Exception propagated to caller
     *   - Validation still executed before repository call
     */
    @Test
    @DisplayName("Should propagate repository exceptions")
    public void testCreateProduct_RepositoryException() {
        // Given
        CreateProductRequest request = ProductTestFixture.createProductRequest();

        doThrow(new RuntimeException("Database error")).when(productRepository).save(any(Product.class));

        // When & Then - Verify exception is propagated
        assertThatThrownBy(() -> productService.create(request))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("Database error");
    }

    // ==================== Phase 2-2 Cycle 1: testGetProduct_Success ====================

    /**
     * Test: Get active product by valid ID → product returned
     *
     * Scenario: Valid product ID with active = true
     * Expected:
     *   - ProductResponse returned with all fields populated
     *   - Fields match the product in repository
     */
    @Test
    @DisplayName("Should return product when valid ID provided")
    public void testGetProduct_Success() {
        // Given
        Long productId = 1L;
        Product product = ProductTestFixture.createProduct(productId);
        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(product));

        // When
        ProductResponse response = productService.getProduct(productId);

        // Then
        assertThat(response)
                .isNotNull()
                .extracting("id", "brand", "productName", "active")
                .containsExactly(productId, "Samsung", "Galaxy S21", true);

        verify(productRepository).findById(productId);
    }

    // ==================== Phase 2-2 Cycle 2: testGetProduct_InactiveProduct_ThrowsException ====================

    /**
     * Test: Get inactive product → ResourceNotFoundException thrown
     *
     * Scenario: Valid product ID but active = false (soft deleted)
     * Expected:
     *   - ResourceNotFoundException thrown
     *   - Exception message indicates product not found
     */
    @Test
    @DisplayName("Should throw exception when product is inactive")
    public void testGetProduct_InactiveProduct_ThrowsException() {
        // Given
        Long productId = 1L;
        Product inactiveProduct = ProductTestFixture.createInactiveProduct(productId);
        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(inactiveProduct));

        // When & Then
        assertThatThrownBy(() -> productService.getProduct(productId))
                .isInstanceOf(com.pms.exception.ResourceNotFoundException.class)
                .hasMessageContaining("Product not found");

        verify(productRepository).findById(productId);
    }

    // ==================== Phase 2-2 Cycle 3: testGetProduct_NonexistentId_ThrowsException ====================

    /**
     * Test: Get non-existent product → ResourceNotFoundException thrown
     *
     * Scenario: Product ID does not exist in repository
     * Expected:
     *   - ResourceNotFoundException thrown
     *   - Repository.findById() was called
     */
    @Test
    @DisplayName("Should throw exception when product does not exist")
    public void testGetProduct_NonexistentId_ThrowsException() {
        // Given
        Long productId = 999L;
        when(productRepository.findById(productId)).thenReturn(java.util.Optional.empty());

        // When & Then
        assertThatThrownBy(() -> productService.getProduct(productId))
                .isInstanceOf(com.pms.exception.ResourceNotFoundException.class)
                .hasMessageContaining("not found");

        verify(productRepository).findById(productId);
    }

    // ==================== Phase 2-2 Cycle 4: testGetAllProducts_Success ====================

    /**
     * Test: Get all products with pagination → Page returned
     *
     * Scenario: Valid pagination parameters (page, size)
     * Expected:
     *   - Page<ProductResponse> returned
     *   - Contains expected products
     *   - Pagination info correct
     */
    @Test
    @DisplayName("Should return page of products with valid pagination")
    public void testGetAllProducts_Success() {
        // Given
        Product product1 = ProductTestFixture.createProduct(1L);
        Product product2 = ProductTestFixture.createLaptopProduct(2L);
        java.util.List<Product> products = java.util.Arrays.asList(product1, product2);

        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        org.springframework.data.domain.Page<Product> productPage = new org.springframework.data.domain.PageImpl<>(products, pageable, 2L);

        when(productRepository.findByActiveTrue(any(org.springframework.data.domain.Pageable.class))).thenReturn(productPage);

        // When
        org.springframework.data.domain.Page<ProductResponse> result = productService.getAllProducts(0, 20, null);

        // Then
        assertThat(result)
                .isNotNull()
                .hasSize(2);
        assertThat(result.getTotalElements()).isEqualTo(2);
        assertThat(result.getNumber()).isEqualTo(0);
        assertThat(result.getSize()).isEqualTo(20);

        verify(productRepository).findByActiveTrue(any(org.springframework.data.domain.Pageable.class));
    }

    /**
     * 「판매채널」 컬럼 (2026-09-23).
     *
     * <p>🔴 채널 수는 <b>페이지의 물품 id 로 한 번</b> 모은다 — 물품마다 세면 한 페이지가 수십 쿼리가 된다.
     * 세는 규칙 자체는 {@code ProductUsageService} 가 소유하고 실제 SQL 로 검증한다
     * ({@code ProductChannelCountTest}). 여기서 지키는 것은 <b>호출 모양</b>이다.</p>
     */
    @Test
    @DisplayName("Should fill the channel count from one batched lookup for the whole page")
    public void testGetAllProducts_ChannelCountBatchedOncePerPage() {
        // Given
        Product product1 = ProductTestFixture.createProduct(1L);
        Product product2 = ProductTestFixture.createLaptopProduct(2L);
        org.springframework.data.domain.Pageable pageable =
                org.springframework.data.domain.PageRequest.of(0, 20);
        when(productRepository.findByActiveTrue(any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(
                        java.util.List.of(product1, product2), pageable, 2L));
        // 2번 물품은 어느 마스터에도 안 붙어 결과 맵에 없다 → 화면엔 0.
        when(productUsageService.countChannelsByProduct(java.util.List.of(1L, 2L)))
                .thenReturn(java.util.Map.of(1L, 3));

        // When
        org.springframework.data.domain.Page<ProductResponse> result =
                productService.getAllProducts(0, 20, null);

        // Then
        assertThat(result.getContent()).extracting(ProductResponse::getChannelCount)
                .containsExactly(3, 0);
        verify(productUsageService, times(1)).countChannelsByProduct(anyCollection());
    }

    // ==================== FEATURE_2612_14: totalOnHand ====================

    @Test
    @DisplayName("Should fill totalOnHand with one query per page, 0 when the ledger has no row")
    public void testGetAllProducts_TotalOnHandBatchedOncePerPage() {
        // Given
        Product product1 = ProductTestFixture.createProduct(1L);
        Product product2 = ProductTestFixture.createLaptopProduct(2L);
        org.springframework.data.domain.Pageable pageable =
                org.springframework.data.domain.PageRequest.of(0, 20);
        when(productRepository.findByActiveTrue(any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(
                        java.util.List.of(product1, product2), pageable, 2L));
        when(stockMovementRepository.findStockSumsByProductIds(java.util.List.of(1L, 2L)))
                .thenReturn(java.util.List.of(new ProductStockSumView(1L, -4L)));

        // When
        org.springframework.data.domain.Page<ProductResponse> result =
                productService.getAllProducts(0, 20, null);

        // Then
        assertThat(result.getContent()).extracting(ProductResponse::getTotalOnHand)
                .containsExactly(-4L, 0L);
        verify(stockMovementRepository, times(1)).findStockSumsByProductIds(anyCollection());
    }

    @Test
    @DisplayName("Should not query stock sums for an empty page")
    public void testGetAllProducts_EmptyPage_SkipsStockSum() {
        // Given
        when(productRepository.searchByKeyword(eq("NonExistent"), isNull(),
                any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(org.springframework.data.domain.Page.empty());

        // When
        productService.getAllProducts(0, 20, "NonExistent");

        // Then
        verify(stockMovementRepository, never()).findStockSumsByProductIds(anyCollection());
    }

    @Test
    @DisplayName("Should leave totalOnHand null on a single product")
    public void testGetProduct_TotalOnHandIsNull() {
        // Given
        when(productRepository.findById(1L))
                .thenReturn(java.util.Optional.of(ProductTestFixture.createProduct(1L)));

        // When
        ProductResponse response = productService.getProduct(1L);

        // Then
        assertThat(response.getTotalOnHand()).isNull();
        verify(stockMovementRepository, never()).findStockSumsByProductIds(anyCollection());
    }

    // ==================== Phase 2-2 Cycle 5: testGetAllProducts_DefaultPageSize ====================

    @Test
    @DisplayName("Should use DEFAULT_PAGE_SIZE when size <= 0")
    public void testGetAllProducts_DefaultPageSize() {
        // Given
        java.util.List<Product> products = java.util.Collections.singletonList(ProductTestFixture.createProduct(1L));
        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        org.springframework.data.domain.Page<Product> productPage = new org.springframework.data.domain.PageImpl<>(products, pageable, 1L);

        when(productRepository.findByActiveTrue(any(org.springframework.data.domain.Pageable.class))).thenReturn(productPage);

        // When - size = 0 should use DEFAULT_PAGE_SIZE (20)
        org.springframework.data.domain.Page<ProductResponse> result = productService.getAllProducts(0, 0, null);

        // Then
        assertThat(result.getSize()).isEqualTo(20);
    }

    // ==================== Phase 2-2 Cycle 6: testGetAllProducts_SortByCreatedDate ====================

    @Test
    @DisplayName("Should sort products by createdDate DESC")
    public void testGetAllProducts_SortByCreatedDate() {
        // Given
        Product product1 = ProductTestFixture.createProduct(1L);
        Product product2 = ProductTestFixture.createProduct(2L);
        java.util.List<Product> products = java.util.Arrays.asList(product2, product1); // product2 created later

        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        org.springframework.data.domain.Page<Product> productPage = new org.springframework.data.domain.PageImpl<>(products, pageable, 2L);

        when(productRepository.findByActiveTrue(any(org.springframework.data.domain.Pageable.class))).thenReturn(productPage);

        // When
        org.springframework.data.domain.Page<ProductResponse> result = productService.getAllProducts(0, 20, null);

        // Then - verify sorting (product2 should be first)
        assertThat(result.getContent())
                .hasSize(2)
                .extracting("id")
                .containsExactly(2L, 1L);
    }

    // ==================== Phase 2-2 Cycle 7: testGetAllProducts_OnlyActiveProducts ====================

    @Test
    @DisplayName("Should only return active products")
    public void testGetAllProducts_OnlyActiveProducts() {
        // Given
        Product activeProduct = ProductTestFixture.createProduct(1L);
        java.util.List<Product> products = java.util.Collections.singletonList(activeProduct);

        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        org.springframework.data.domain.Page<Product> productPage = new org.springframework.data.domain.PageImpl<>(products, pageable, 1L);

        when(productRepository.findByActiveTrue(any(org.springframework.data.domain.Pageable.class))).thenReturn(productPage);

        // When
        org.springframework.data.domain.Page<ProductResponse> result = productService.getAllProducts(0, 20, null);

        // Then
        assertThat(result.getContent())
                .allMatch(p -> p.getActive().equals(true));
    }

    // ==================== Phase 2-2 Cycle 8: testGetAllProducts_SearchByKeyword_Success ====================

    @Test
    @DisplayName("Should search by keyword and return filtered products")
    public void testGetAllProducts_SearchByKeyword_Success() {
        // Given
        Product product = ProductTestFixture.createProduct(1L);
        java.util.List<Product> products = java.util.Collections.singletonList(product);

        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        org.springframework.data.domain.Page<Product> productPage = new org.springframework.data.domain.PageImpl<>(products, pageable, 1L);

        when(productRepository.searchByKeyword(eq("Samsung"), isNull(), any(org.springframework.data.domain.Pageable.class))).thenReturn(productPage);

        // When
        org.springframework.data.domain.Page<ProductResponse> result = productService.getAllProducts(0, 20, "Samsung");

        // Then
        assertThat(result)
                .isNotNull()
                .hasSize(1);

        // A word is not an id: the id branch is switched off with a null.
        verify(productRepository).searchByKeyword(eq("Samsung"), isNull(), any(org.springframework.data.domain.Pageable.class));
    }

    // ==================== Search by product id (2609_73) ====================

    /**
     * A numeric keyword is ALSO handed over as a parsed id — the text match is not dropped, the two are
     * ORed in the query, so "500" still finds a product named "500ml 생수".
     */
    @Test
    @DisplayName("Should pass a numeric keyword to the repository as a parsed product id")
    public void testGetAllProducts_NumericSearch_PassesParsedId() {
        // Given
        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        org.springframework.data.domain.Page<Product> productPage = new org.springframework.data.domain.PageImpl<>(
                java.util.Collections.singletonList(ProductTestFixture.createProduct(152L)), pageable, 1L);

        when(productRepository.searchByKeyword(eq("152"), eq(152L), any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(productPage);

        // When - the box is trimmed before both the text and the id reading
        org.springframework.data.domain.Page<ProductResponse> result = productService.getAllProducts(0, 20, " 152 ");

        // Then
        assertThat(result).hasSize(1);
        verify(productRepository).searchByKeyword(eq("152"), eq(152L), any(org.springframework.data.domain.Pageable.class));
    }

    /**
     * 🔴 A number too large for a {@code Long} must not blow up the request — it is simply not an id, so
     * the search falls back to the text match alone.
     */
    @Test
    @DisplayName("Should treat an out-of-range number as text, not as an id")
    public void testGetAllProducts_OverflowNumericSearch_IsNotAnId() {
        // Given
        String tooBig = "99999999999999999999999999";
        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        org.springframework.data.domain.Page<Product> emptyPage = new org.springframework.data.domain.PageImpl<>(
                java.util.Collections.emptyList(), pageable, 0L);

        when(productRepository.searchByKeyword(eq(tooBig), isNull(), any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(emptyPage);

        // When / Then - no NumberFormatException reaches the caller
        assertThatCode(() -> productService.getAllProducts(0, 20, tooBig)).doesNotThrowAnyException();
        verify(productRepository).searchByKeyword(eq(tooBig), isNull(), any(org.springframework.data.domain.Pageable.class));
    }

    // ==================== Phase 2-2 Cycle 9: testGetAllProducts_EmptySearch_AllProducts ====================

    @Test
    @DisplayName("Should return all products when search is blank")
    public void testGetAllProducts_EmptySearch_AllProducts() {
        // Given
        Product product1 = ProductTestFixture.createProduct(1L);
        Product product2 = ProductTestFixture.createLaptopProduct(2L);
        java.util.List<Product> products = java.util.Arrays.asList(product1, product2);

        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        org.springframework.data.domain.Page<Product> productPage = new org.springframework.data.domain.PageImpl<>(products, pageable, 2L);

        when(productRepository.findByActiveTrue(any(org.springframework.data.domain.Pageable.class))).thenReturn(productPage);

        // When - blank search should use findByActiveTrue()
        org.springframework.data.domain.Page<ProductResponse> result = productService.getAllProducts(0, 20, "   ");

        // Then
        assertThat(result)
                .isNotNull()
                .hasSize(2);

        verify(productRepository).findByActiveTrue(any(org.springframework.data.domain.Pageable.class));
    }

    // ==================== Phase 2-2 Cycle 10: testGetAllProducts_SearchNoResults ====================

    @Test
    @DisplayName("Should return empty page when search has no results")
    public void testGetAllProducts_SearchNoResults() {
        // Given
        java.util.List<Product> emptyList = java.util.Collections.emptyList();

        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        org.springframework.data.domain.Page<Product> emptyPage = new org.springframework.data.domain.PageImpl<>(emptyList, pageable, 0L);

        when(productRepository.searchByKeyword(eq("NonExistent"), isNull(), any(org.springframework.data.domain.Pageable.class))).thenReturn(emptyPage);

        // When
        org.springframework.data.domain.Page<ProductResponse> result = productService.getAllProducts(0, 20, "NonExistent");

        // Then
        assertThat(result)
                .isNotNull()
                .isEmpty();
        assertThat(result.getTotalElements()).isEqualTo(0);
    }

    // ==================== Phase 2-3 Cycle 1: testUpdateProduct_Success ====================

    /**
     * Test: Update product with valid request → product updated
     *
     * Scenario: Valid product ID + valid UpdateProductRequest
     * Expected:
     *   - Product updated with new values
     *   - active field unchanged
     *   - createdAt unchanged, updatedAt updated
     */
    @Test
    @DisplayName("Should update product when valid request provided")
    public void testUpdateProduct_Success() {
        // Given
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);
        UpdateProductRequest updateRequest = ProductTestFixture.createUpdateRequest();

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(existingProduct));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        // When
        ProductResponse response = productService.updateProduct(productId, updateRequest);

        // Then
        assertThat(response)
                .isNotNull()
                .extracting("id", "brand", "productName", "active")
                .containsExactly(productId, "Apple", "iPhone 15", true);

        verify(productRepository).findById(productId);
        verify(productRepository).save(any(Product.class));
    }

    // ==================== 가격 변경 이력 훅 ② (PLAN 2609_28 D23) ====================

    /**
     * 🔴 역산 불가 구멍을 메우는 훅: 화면에서 직접 고친 원가는 purchase_record 로 되짚을 수 없다.
     */
    @Test
    @DisplayName("Should record a PRODUCT_EDIT cost change when the price field is sent")
    public void testProductEditRecordsProductEdit() {
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);   // price 999.99
        UpdateProductRequest updateRequest = ProductTestFixture.createUpdateRequest();   // price 1299.99

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(existingProduct));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        productService.updateProduct(productId, updateRequest);

        verify(priceHistoryRecorder).recordProductCost(any(Product.class),
                eq(new BigDecimal("999.99")), eq(new BigDecimal("1299.99")),
                eq(PriceChangeReason.PRODUCT_EDIT), isNull());
    }

    @Test
    @DisplayName("Should record nothing when the update never mentions the price")
    public void testProductEditWithoutPriceChangeRecordsNothing() {
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);
        UpdateProductRequest nameOnly = UpdateProductRequest.builder()
                .productName(java.util.Optional.of("이름만 변경")).build();

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(existingProduct));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        productService.updateProduct(productId, nameOnly);

        verifyNoInteractions(priceHistoryRecorder);
    }

    // ==================== Phase 2-3 Cycle 2: testUpdateProduct_PartialUpdate ====================

    @Test
    @DisplayName("Should update only specified fields in partial update")
    public void testUpdateProduct_PartialUpdate() {
        // Given
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);
        UpdateProductRequest partialUpdate = ProductTestFixture.createPartialUpdateRequest();

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(existingProduct));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        // When
        ProductResponse response = productService.updateProduct(productId, partialUpdate);

        // Then
        assertThat(response)
                .isNotNull()
                .hasFieldOrPropertyWithValue("id", productId);

        verify(productRepository).findById(productId);
        verify(productRepository).save(any(Product.class));
    }

    // ==================== Phase 2-3 Cycle 3: testUpdateProduct_PartialUpdate_AllFieldsOptional ====================

    @Test
    @DisplayName("Should preserve unspecified fields when fields are null")
    public void testUpdateProduct_PartialUpdate_AllFieldsOptional() {
        // Given
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);
        UpdateProductRequest emptyUpdate = UpdateProductRequest.builder().build();

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(existingProduct));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        // When
        ProductResponse response = productService.updateProduct(productId, emptyUpdate);

        // Then
        assertThat(response)
                .isNotNull()
                .extracting("brand", "productName")
                .containsExactly("Samsung", "Galaxy S21");

        verify(productRepository).findById(productId);
    }

    // ==================== Phase 2-3 Cycle 4: testUpdateProduct_InvalidPrice_ThrowsException ====================

    @Test
    @DisplayName("Should throw exception when update price is invalid")
    public void testUpdateProduct_InvalidPrice_ThrowsException() {
        // Given
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);
        UpdateProductRequest invalidPriceRequest = UpdateProductRequest.builder()
                .price(java.util.Optional.of(java.math.BigDecimal.ZERO))
                .build();

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(existingProduct));

        // When & Then
        assertThatThrownBy(() -> productService.updateProduct(productId, invalidPriceRequest))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Price must be positive");

        verify(productRepository, never()).save(any(Product.class));
    }

    // ==================== Phase 2-3 Cycle 5: testUpdateProduct_InvalidUnit_ThrowsException ====================

    @Test
    @DisplayName("Should throw exception when update unit is invalid")
    public void testUpdateProduct_InvalidUnit_ThrowsException() {
        // Given
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);
        UpdateProductRequest invalidUnitRequest = UpdateProductRequest.builder()
                .netContentUnit(java.util.Optional.of("INVALID"))
                .build();

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(existingProduct));

        // When & Then
        assertThatThrownBy(() -> productService.updateProduct(productId, invalidUnitRequest))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("netContentUnit must be one of");

        verify(productRepository, never()).save(any(Product.class));
    }

    // ==================== Phase 2-3 Cycle 6: testUpdateProduct_NonexistentId_ThrowsException ====================

    @Test
    @DisplayName("Should throw exception when updating non-existent product")
    public void testUpdateProduct_NonexistentId_ThrowsException() {
        // Given
        Long productId = 999L;
        UpdateProductRequest updateRequest = ProductTestFixture.createUpdateRequest();
        when(productRepository.findById(productId)).thenReturn(java.util.Optional.empty());

        // When & Then
        assertThatThrownBy(() -> productService.updateProduct(productId, updateRequest))
                .isInstanceOf(com.pms.exception.ResourceNotFoundException.class)
                .hasMessageContaining("not found");

        verify(productRepository).findById(productId);
        verify(productRepository, never()).save(any(Product.class));
    }

    // ==================== Phase 2-3 Cycle 7: testUpdateProduct_InactiveProduct_ThrowsException ====================

    @Test
    @DisplayName("Should throw exception when updating inactive (soft deleted) product")
    public void testUpdateProduct_InactiveProduct_ThrowsException() {
        // Given
        Long productId = 1L;
        Product inactiveProduct = ProductTestFixture.createInactiveProduct(productId);
        UpdateProductRequest updateRequest = ProductTestFixture.createUpdateRequest();

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(inactiveProduct));

        // When & Then
        assertThatThrownBy(() -> productService.updateProduct(productId, updateRequest))
                .isInstanceOf(com.pms.exception.ResourceNotFoundException.class)
                .hasMessageContaining("not found");

        verify(productRepository).findById(productId);
        verify(productRepository, never()).save(any(Product.class));
    }

    // ==================== Phase 2-4 Cycle 1: testDeleteProduct_Success ====================

    @Test
    @DisplayName("Should soft delete product when valid ID provided")
    public void testDeleteProduct_Success() {
        // Given
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(existingProduct));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        // When
        givenDeletable(productId);
        productService.deleteProduct(productId);

        // Then
        verify(productRepository).findById(productId);
        verify(productRepository).save(any(Product.class));
    }

    // ==================== Phase 2-4 Cycle 2: testDeleteProduct_NonexistentId_ThrowsException ====================

    @Test
    @DisplayName("Should throw exception when deleting non-existent product")
    public void testDeleteProduct_NonexistentId_ThrowsException() {
        // Given
        Long productId = 999L;

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.empty());

        // When & Then
        assertThatThrownBy(() -> productService.deleteProduct(productId))
                .isInstanceOf(com.pms.exception.ResourceNotFoundException.class)
                .hasMessageContaining("not found");

        verify(productRepository).findById(productId);
        verify(productRepository, never()).save(any(Product.class));
    }

    // ==================== Phase 2-4 Cycle 3: testDeleteProduct_InactiveProduct_ThrowsException ====================

    @Test
    @DisplayName("Should throw exception when deleting inactive (already soft deleted) product")
    public void testDeleteProduct_InactiveProduct_ThrowsException() {
        // Given
        Long productId = 1L;
        Product inactiveProduct = ProductTestFixture.createInactiveProduct(productId);

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(inactiveProduct));

        // When & Then
        assertThatThrownBy(() -> productService.deleteProduct(productId))
                .isInstanceOf(com.pms.exception.ResourceNotFoundException.class)
                .hasMessageContaining("not found");

        verify(productRepository).findById(productId);
        verify(productRepository, never()).save(any(Product.class));
    }

    // ==================== Phase 2-4 Cycle 4: testDeleteProduct_SoftDelete_NotHardDelete ====================

    @Test
    @DisplayName("Should soft delete product (not hard delete from database)")
    public void testDeleteProduct_SoftDelete_NotHardDelete() {
        // Given
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(existingProduct));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> {
            Product product = invocation.getArgument(0);
            // Verify that product is still in repository after save
            when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(product));
            return product;
        });

        // When
        givenDeletable(productId);
        productService.deleteProduct(productId);

        // Then - verify product still exists in database
        assertThat(productRepository.findById(productId))
                .isPresent()
                .get()
                .hasFieldOrPropertyWithValue("active", false);
    }

    // ==================== Phase 2-4 Cycle 5: testDeleteProduct_CannotGetAfterDelete ====================

    @Test
    @DisplayName("Should not be able to get product after soft delete")
    public void testDeleteProduct_CannotGetAfterDelete() {
        // Given
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);

        when(productRepository.findById(productId))
                .thenReturn(java.util.Optional.of(existingProduct))  // First call in deleteProduct
                .thenReturn(java.util.Optional.of(existingProduct.builder().active(false).build()));  // After soft delete

        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        // When - delete the product
        givenDeletable(productId);
        productService.deleteProduct(productId);

        // Then - verify getProduct throws exception
        Product deletedProduct = existingProduct.builder().active(false).build();
        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(deletedProduct));

        assertThatThrownBy(() -> productService.getProduct(productId))
                .isInstanceOf(com.pms.exception.ResourceNotFoundException.class);
    }

    // ==================== Phase 2-4 Cycle 6: testDeleteProduct_CannotUpdateAfterDelete ====================

    @Test
    @DisplayName("Should not be able to update product after soft delete")
    public void testDeleteProduct_CannotUpdateAfterDelete() {
        // Given
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);
        UpdateProductRequest updateRequest = ProductTestFixture.createUpdateRequest();

        when(productRepository.findById(productId))
                .thenReturn(java.util.Optional.of(existingProduct))  // First call in deleteProduct
                .thenReturn(java.util.Optional.of(existingProduct.builder().active(false).build()));  // After soft delete

        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        // When - delete the product
        givenDeletable(productId);
        productService.deleteProduct(productId);

        // Then - verify updateProduct throws exception
        Product deletedProduct = existingProduct.builder().active(false).build();
        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(deletedProduct));

        assertThatThrownBy(() -> productService.updateProduct(productId, updateRequest))
                .isInstanceOf(com.pms.exception.ResourceNotFoundException.class);
    }

    // ==================== FEATURE_2609_69: delete guard ====================

    @Test
    @DisplayName("Should refuse to delete a product still linked to a master or listing option - 409")
    public void testDeleteProductBlockedWhenLinked() {
        // Given
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(existingProduct));
        when(productUsageService.getUsage(productId)).thenReturn(usage(productId, false,
                java.util.List.of("마스터 상품 2개(마스터 상품 화면에서 해제)")));

        // When & Then
        assertThatThrownBy(() -> productService.deleteProduct(productId))
                .isInstanceOf(ProductInUseException.class)
                .hasMessageContaining("마스터 상품 2개")
                .hasMessageContaining("삭제할 수 없습니다");

        verify(productRepository, never()).save(any(Product.class));
    }

    @Test
    @DisplayName("Should soft delete when the product has no links - active=false is persisted")
    public void testDeleteProductSucceedsWhenUnlinked() {
        // Given
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(existingProduct));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));
        givenDeletable(productId);

        // When
        productService.deleteProduct(productId);

        // Then
        org.mockito.ArgumentCaptor<Product> captor = org.mockito.ArgumentCaptor.forClass(Product.class);
        verify(productRepository, times(1)).save(captor.capture());
        assertThat(captor.getValue().getActive()).isFalse();
        assertThat(captor.getValue().getId()).isEqualTo(productId);
    }

    /**
     * 🔴 The delete must let go of the barcode.
     *
     * <p>The row survives the soft delete with every column, and {@code uq_products_tenant_barcode}
     * (changeset 098) counts hidden rows — so a barcode left here would be reserved forever and the
     * product that replaces the deleted one could never take it over. The end-to-end proof is
     * {@code ProductBarcodeReleaseIntegrationTest}; this one pins the write itself.</p>
     */
    @Test
    @DisplayName("Should clear the barcode when soft deleting so the code can be reused")
    public void testDeleteProductReleasesBarcode() {
        // Given - the fixture carries barcode 1234567890123
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(existingProduct));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));
        givenDeletable(productId);

        // When
        productService.deleteProduct(productId);

        // Then
        org.mockito.ArgumentCaptor<Product> captor = org.mockito.ArgumentCaptor.forClass(Product.class);
        verify(productRepository).save(captor.capture());
        assertThat(captor.getValue().getBarcodeId()).isNull();
        assertThat(captor.getValue().getActive()).isFalse();
        // Everything else survives the delete - only active and barcodeId change
        assertThat(captor.getValue().getProductName()).isEqualTo(existingProduct.getProductName());
    }

    // ==================== Barcode uniqueness (changeset 098) ====================

    /**
     * 🔴 The guard exists so the user gets a readable 409 instead of a raw constraint violation, and the
     * message has to name the product already holding the code — otherwise the owner of a soft-deleted
     * duplicate is invisible and the clash cannot be resolved.
     */
    @Test
    @DisplayName("Should reject a create whose barcode another product already owns")
    public void testCreateRejectsDuplicateBarcode() {
        CreateProductRequest request = ProductTestFixture.createValidRequest();   // barcode 1234567890123
        Product owner = ProductTestFixture.createProduct(7L);

        when(productRepository.findAllByBarcodeId("1234567890123"))
                .thenReturn(java.util.List.of(owner));

        assertThatThrownBy(() -> productService.create(request))
                .isInstanceOf(com.pms.exception.BusinessException.class)
                .hasMessageContaining("7")
                .hasMessageContaining("Galaxy S21");
        verify(productRepository, never()).save(any(Product.class));
    }

    @Test
    @DisplayName("Should reject an update whose barcode another product already owns")
    public void testUpdateRejectsDuplicateBarcode() {
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);
        UpdateProductRequest request = UpdateProductRequest.builder()
                .barcodeId(java.util.Optional.of("9876543210123")).build();
        Product owner = ProductTestFixture.createLaptopProduct(9L);   // same barcode

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(existingProduct));
        when(productRepository.findAllByBarcodeId("9876543210123")).thenReturn(java.util.List.of(owner));

        assertThatThrownBy(() -> productService.updateProduct(productId, request))
                .isInstanceOf(com.pms.exception.BusinessException.class)
                .hasMessageContaining("9")
                .hasMessageContaining("XPS 15");
        verify(productRepository, never()).save(any(Product.class));
    }

    /**
     * 🔴 Regression. Nothing forces a client to strip the unchanged barcode out of an edit, so a guard that
     * did not exclude the product itself would make EVERY product with a barcode uneditable.
     */
    @Test
    @DisplayName("Should accept an update that resends the product's own barcode")
    public void testUpdateAcceptsOwnBarcode() {
        Long productId = 1L;
        Product existingProduct = ProductTestFixture.createProduct(productId);   // barcode 1234567890123
        UpdateProductRequest request = UpdateProductRequest.builder()
                .barcodeId(java.util.Optional.of("1234567890123"))
                .productName(java.util.Optional.of("Galaxy S21 Ultra"))
                .build();

        when(productRepository.findById(productId)).thenReturn(java.util.Optional.of(existingProduct));
        when(productRepository.findAllByBarcodeId("1234567890123"))
                .thenReturn(java.util.List.of(existingProduct));
        when(productRepository.save(any(Product.class))).thenAnswer(i -> i.getArgument(0));

        ProductResponse response = productService.updateProduct(productId, request);

        assertThat(response.getBarcodeId()).isEqualTo("1234567890123");
        assertThat(response.getProductName()).isEqualTo("Galaxy S21 Ultra");
    }

    /**
     * "" and null must not be two different states: the unique key ignores NULLs but would treat empty
     * strings as ordinary colliding values, so the second blank-barcode product would die on a DB error.
     * Surrounding whitespace is stripped for the same reason (" 123 " and "123" are the same code).
     */
    @Test
    @DisplayName("Should store a blank barcode as null and trim a padded one")
    public void testCreateNormalizesBarcode() {
        when(productRepository.save(any(Product.class))).thenAnswer(i -> i.getArgument(0));

        productService.create(CreateProductRequest.builder()
                .productName("바코드 없는 물품").barcodeId("   ").build());
        productService.create(CreateProductRequest.builder()
                .productName("공백 낀 바코드").barcodeId("  1234567890123  ").build());

        org.mockito.ArgumentCaptor<Product> captor = org.mockito.ArgumentCaptor.forClass(Product.class);
        verify(productRepository, times(2)).save(captor.capture());
        assertThat(captor.getAllValues().get(0).getBarcodeId()).isNull();
        assertThat(captor.getAllValues().get(1).getBarcodeId()).isEqualTo("1234567890123");
        // A blank barcode never even asks the database whether it is taken
        verify(productRepository, never()).findAllByBarcodeId("");
    }

    // ==================== 구매처 · 개수 · 단위만 입력 (FEATURE_2609_76) ====================

    private PurchasePlace place(Long id, String name, int sortOrder) {
        return PurchasePlace.builder().id(id).name(name).sortOrder(sortOrder).build();
    }

    @Test
    @DisplayName("Create links the chosen purchase places in list order and returns their names (D1 · D3)")
    public void testCreateLinksPurchasePlacesInListOrder() {
        when(purchasePlaceRepository.findScopedByIdIn(any()))
                .thenReturn(java.util.List.of(place(3L, "노브랜드", 2), place(1L, "이마트", 0)));
        when(productRepository.save(any(Product.class))).thenReturn(ProductTestFixture.createProduct(1L));

        ProductResponse response = productService.create(CreateProductRequest.builder()
                .productName("라면").purchasePlaceIds(java.util.List.of(3L, 1L, 3L)).build());

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.List<ProductPurchasePlace>> captor =
                org.mockito.ArgumentCaptor.forClass(java.util.List.class);
        verify(productPurchasePlaceRepository).saveAll(captor.capture());
        assertThat(captor.getValue()).extracting(link -> link.getPurchasePlace().getId())
                .containsExactly(1L, 3L);                                   // duplicate 3 collapsed, list order
        assertThat(response.getPurchasePlaces()).extracting(PurchasePlaceRef::name)
                .containsExactly("이마트", "노브랜드");
    }

    @Test
    @DisplayName("An id that is not one of this tenant's purchase places is a 400 and saves nothing")
    public void testCreateRejectsUnknownPurchasePlace() {
        when(purchasePlaceRepository.findScopedByIdIn(any())).thenReturn(java.util.List.of(place(1L, "이마트", 0)));

        assertThatThrownBy(() -> productService.create(CreateProductRequest.builder()
                .productName("라면").purchasePlaceIds(java.util.List.of(1L, 99L)).build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("없는 구매처가 있습니다: [99]");
        verify(productRepository, never()).save(any(Product.class));
    }

    @Test
    @DisplayName("Update replaces the set: removed links are deleted, new ones inserted, kept ones untouched")
    public void testUpdateReplacesPurchasePlaces() {
        Product existing = ProductTestFixture.createProduct(1L);
        PurchasePlace emart = place(1L, "이마트", 0);
        PurchasePlace costco = place(2L, "코스트코", 1);
        PurchasePlace noBrand = place(3L, "노브랜드", 2);
        ProductPurchasePlace emartLink = ProductPurchasePlace.builder().id(10L).product(existing).purchasePlace(emart).build();
        ProductPurchasePlace costcoLink = ProductPurchasePlace.builder().id(11L).product(existing).purchasePlace(costco).build();
        when(productRepository.findById(1L)).thenReturn(java.util.Optional.of(existing));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(purchasePlaceRepository.findScopedByIdIn(any())).thenReturn(java.util.List.of(costco, noBrand));
        when(productPurchasePlaceRepository.findWithPlaceByProductIdIn(java.util.List.of(1L)))
                .thenReturn(java.util.List.of(emartLink, costcoLink));

        productService.updateProduct(1L, UpdateProductRequest.builder()
                .purchasePlaceIds(java.util.Optional.of(java.util.List.of(2L, 3L))).build());

        verify(productPurchasePlaceRepository).deleteAll(java.util.List.of(emartLink));
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.List<ProductPurchasePlace>> captor =
                org.mockito.ArgumentCaptor.forClass(java.util.List.class);
        verify(productPurchasePlaceRepository).saveAll(captor.capture());
        assertThat(captor.getValue()).extracting(link -> link.getPurchasePlace().getId()).containsExactly(3L);
    }

    @Test
    @DisplayName("Update without purchasePlaceIds leaves the links alone")
    public void testUpdateWithoutPurchasePlaceIdsKeepsLinks() {
        when(productRepository.findById(1L)).thenReturn(java.util.Optional.of(ProductTestFixture.createProduct(1L)));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        productService.updateProduct(1L, UpdateProductRequest.builder()
                .brand(java.util.Optional.of("농심")).build());

        verify(purchasePlaceRepository, never()).findScopedByIdIn(any());
        verify(productPurchasePlaceRepository, never()).deleteAll(any());
        verify(productPurchasePlaceRepository, never()).saveAll(any());
    }

    @Test
    @DisplayName("A piece count with a known unit is stored as an integer (D6 · D12)")
    public void testCreateStoresCount() {
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        productService.create(CreateProductRequest.builder().productName("물티슈")
                .countQuantity(new BigDecimal("30")).countUnit("매").build());

        org.mockito.ArgumentCaptor<Product> captor = org.mockito.ArgumentCaptor.forClass(Product.class);
        verify(productRepository).save(captor.capture());
        assertThat(captor.getValue().getCountQuantity()).isEqualTo(30);
        assertThat(captor.getValue().getCountUnit()).isEqualTo("매");
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {
            "30  |    | countUnit is required when countQuantity is provided",
            "    | 개 | countQuantity is required when countUnit is provided",
            "0   | 개 | countQuantity must be a whole number of 1 or more",
            "1.5 | 개 | countQuantity must be a whole number of 1 or more",
            "30  | 박스 | countUnit must be one of: 개, 장, 매, 봉, 팩, 롤, 입"
    })
    @DisplayName("A broken piece count pair is a 400 and saves nothing (D6 · D12)")
    public void testCreateRejectsBrokenCount(BigDecimal quantity, String unit, String message) {
        assertThatThrownBy(() -> productService.create(CreateProductRequest.builder().productName("물티슈")
                .countQuantity(quantity).countUnit(unit).build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
        verify(productRepository, never()).save(any(Product.class));
    }

    @Test
    @DisplayName("Sending countUnit \"\" with no countQuantity clears the stored count")
    public void testUpdateClearsCountWhenUnitSentBlank() {
        Product existing = ProductTestFixture.createProduct(1L).toBuilder().countQuantity(30).countUnit("매").build();
        when(productRepository.findById(1L)).thenReturn(java.util.Optional.of(existing));
        when(productRepository.save(any(Product.class))).thenAnswer(invocation -> invocation.getArgument(0));

        productService.updateProduct(1L, UpdateProductRequest.builder()
                .countUnit(java.util.Optional.of("")).build());

        org.mockito.ArgumentCaptor<Product> captor = org.mockito.ArgumentCaptor.forClass(Product.class);
        verify(productRepository).save(captor.capture());
        assertThat(captor.getValue().getCountQuantity()).isNull();
        assertThat(captor.getValue().getCountUnit()).isNull();
    }

    @Test
    @DisplayName("A net content unit with no amount is refused (D18)")
    public void testCreateRejectsUnitWithoutNetContent() {
        assertThatThrownBy(() -> productService.create(CreateProductRequest.builder().productName("우유")
                .netContentUnit("ML").build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("netContent is required when netContentUnit is provided");
        verify(productRepository, never()).save(any(Product.class));
    }
}
