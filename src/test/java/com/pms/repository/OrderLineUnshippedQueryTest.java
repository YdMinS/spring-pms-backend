package com.pms.repository;

import com.pms.common.TestJpaConfig;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterProductOptionItem;
import com.pms.domain.Order;
import com.pms.domain.OrderLine;
import com.pms.domain.OrderStatus;
import com.pms.domain.Platform;
import com.pms.domain.Product;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.Seller;
import com.pms.fixture.MarketplaceAccountFixture;
import com.pms.security.crypto.AesAttributeConverter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Candidate line queries of the shortage reattach against a real DB (FEATURE_2612_03 / D57 · R19).
 *
 * <p>The listing option → master option → option item join and the unshipped filter live in JPQL, so mocks cannot
 * prove them.</p>
 */
@DataJpaTest
@ActiveProfiles("test")
@Import({TestJpaConfig.class, AesAttributeConverter.class})
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class OrderLineUnshippedQueryTest {

    private static final List<OrderStatus> OPEN = List.of(OrderStatus.PAID, OrderStatus.PREPARING);
    private static final LocalDateTime ORDERED_AT = LocalDateTime.of(2026, 12, 5, 10, 0);

    private final OrderLineRepository orderLineRepository;
    private final TestEntityManager em;

    private Seller seller;
    private MarketplaceAccount account;
    private Product product10;
    private Long m1Id;
    private OrderLine paidP1;
    private OrderLine emptyP1;
    private OrderLine paidUnlinked;

    OrderLineUnshippedQueryTest(OrderLineRepository orderLineRepository, TestEntityManager em) {
        this.orderLineRepository = orderLineRepository;
        this.em = em;
    }

    /**
     * M1 option O1 (products 10 · 20) · M2 option O2 (product 10) · listing options P1 → O1 · P2 → O2 · one order with
     * 5 lines: PAID → P1 · no status → P1 · SHIPPED → P1 · PAID → P2 · PAID without a listing option.
     */
    @BeforeEach
    void setUp() {
        seller = em.persist(Seller.builder().sellerName("셀러A").businessRegistration("111-11-11111").build());
        account = MarketplaceAccountFixture.coupangAccount(em, seller);
        product10 = em.persist(Product.builder().productName("생수").active(true).build());
        Product product20 = em.persist(Product.builder().productName("컵").active(true).build());

        MasterProductOption o1 = masterOption("M1", List.of(product10, product20));
        MasterProductOption o2 = masterOption("M2", List.of(product10));
        m1Id = o1.getMasterProduct().getId();
        ProductListingOption p1 = listingOption(o1);
        ProductListingOption p2 = listingOption(o2);

        Order order = em.persist(Order.builder()
                .marketplaceAccount(account).platform(Platform.COUPANG)
                .externalOrderId("O-1").orderedAt(ORDERED_AT).build());
        paidP1 = line(order, OrderStatus.PAID, p1);
        emptyP1 = line(order, null, p1);
        line(order, OrderStatus.SHIPPED, p1);
        line(order, OrderStatus.PAID, p2);
        paidUnlinked = line(order, OrderStatus.PAID, null);
        em.flush();
        em.clear();
    }

    private MasterProductOption masterOption(String name, List<Product> products) {
        MasterProduct master = em.persist(MasterProduct.builder().name(name).active(true).build());
        MasterProductOption option = em.persist(MasterProductOption.builder()
                .masterProduct(master).name("기본").build());
        for (Product product : products) {
            em.persist(MasterProductOptionItem.builder().option(option).product(product).quantity(1).build());
        }
        return option;
    }

    private ProductListingOption listingOption(MasterProductOption masterOption) {
        MasterProduct master = masterOption.getMasterProduct();
        ProductListing cell = em.persist(ProductListing.builder()
                .seller(seller).platform(Platform.COUPANG).name(master.getName()).masterProduct(master).build());
        return em.persist(ProductListingOption.builder()
                .productListing(cell).masterProductOption(masterOption)
                .optionName("기본").sellingPrice(new BigDecimal("10000")).build());
    }

    private OrderLine line(Order order, OrderStatus status, ProductListingOption listingOption) {
        return em.persist(OrderLine.builder()
                .order(order).productListingOption(listingOption).status(status).itemName("생수")
                .orderQty(2).cancelQty(0).holdQty(0)
                .unitPrice(new BigDecimal("1000")).lineAmount(new BigDecimal("2000"))
                .discountAmount(BigDecimal.ZERO)
                .build());
    }

    @Test
    void testFindUnshippedForMasterProductFollowsOptionItems() {
        List<OrderLine> lines = orderLineRepository.findUnshippedForMasterProduct(OPEN, m1Id, product10.getId());
        em.clear();

        assertThat(lines).extracting(OrderLine::getId)
                .containsExactlyInAnyOrder(paidP1.getId(), emptyP1.getId());
        assertThat(lines.get(0).getOrder().getExternalOrderId()).isEqualTo("O-1");
    }

    @Test
    void testFindUnshippedUnlinkedWithOrderKeepsEmptyLinkOnly() {
        List<OrderLine> lines = orderLineRepository.findUnshippedUnlinkedWithOrder(OPEN);

        assertThat(lines).extracting(OrderLine::getId).containsExactly(paidUnlinked.getId());
    }
}
