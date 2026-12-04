package com.pms.repository;

import com.pms.common.TestJpaConfig;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductComponent;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterUnitShortage;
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
 * Shortage and component lock queries against a real DB (FEATURE_2612_03 / R17 · R22 · R24 · D57).
 *
 * <p>The unshipped filters, the listing-option join and the lock order live in JPQL, so mocks cannot prove them.</p>
 */
@DataJpaTest
@ActiveProfiles("test")
@Import({TestJpaConfig.class, AesAttributeConverter.class})
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class MasterUnitShortageRepositoryTest {

    private static final List<OrderStatus> OPEN = List.of(OrderStatus.PAID, OrderStatus.PREPARING);
    private static final LocalDateTime ORDERED_AT = LocalDateTime.of(2026, 12, 1, 10, 0);

    private final MasterUnitShortageRepository shortageRepository;
    private final MasterProductComponentRepository componentRepository;
    private final TestEntityManager em;

    private Seller seller;
    private MarketplaceAccount account;

    MasterUnitShortageRepositoryTest(MasterUnitShortageRepository shortageRepository,
                                     MasterProductComponentRepository componentRepository, TestEntityManager em) {
        this.shortageRepository = shortageRepository;
        this.componentRepository = componentRepository;
        this.em = em;
    }

    @BeforeEach
    void setUp() {
        seller = em.persist(Seller.builder().sellerName("셀러A").businessRegistration("111-11-11111").build());
        account = MarketplaceAccountFixture.coupangAccount(em, seller);
    }

    // ---- fixtures ----

    private Product product(String name) {
        return em.persist(Product.builder().productName(name).active(true).build());
    }

    private Order order(String externalOrderId) {
        return em.persist(Order.builder()
                .marketplaceAccount(account).platform(Platform.COUPANG)
                .externalOrderId(externalOrderId).orderedAt(ORDERED_AT).build());
    }

    private OrderLine line(Order order, OrderStatus status, ProductListingOption listingOption) {
        return em.persist(OrderLine.builder()
                .order(order).productListingOption(listingOption).status(status).itemName("생수")
                .orderQty(2).cancelQty(0).holdQty(0)
                .unitPrice(new BigDecimal("1000")).lineAmount(new BigDecimal("2000"))
                .discountAmount(BigDecimal.ZERO)
                .build());
    }

    private MasterUnitShortage shortage(OrderLine line, Product product, int shortUnits) {
        return em.persist(MasterUnitShortage.builder().orderLine(line).product(product).shortUnits(shortUnits).build());
    }

    /** A master with one option and one listing option linked to it. */
    private ProductListingOption listingOptionOfNewMaster(String name) {
        MasterProduct master = em.persist(MasterProduct.builder().name(name).active(true).build());
        MasterProductOption masterOption = em.persist(MasterProductOption.builder()
                .masterProduct(master).name("기본").build());
        ProductListing cell = em.persist(ProductListing.builder()
                .seller(seller).platform(Platform.COUPANG).name(name).masterProduct(master).build());
        return em.persist(ProductListingOption.builder()
                .productListing(cell).masterProductOption(masterOption)
                .optionName("기본").sellingPrice(new BigDecimal("10000")).build());
    }

    // ---- tests ----

    @Test
    void testLockByMasterProductIdOrdersByProductId() {
        Product a = product("A");
        Product b = product("B");
        MasterProduct master = em.persist(MasterProduct.builder().name("마스터").active(true).build());
        em.persist(MasterProductComponent.builder().masterProduct(master).product(b).build());
        em.persist(MasterProductComponent.builder().masterProduct(master).product(a).build());
        em.flush();
        em.clear();

        List<MasterProductComponent> locked = componentRepository.lockByMasterProductId(master.getId());

        assertThat(locked).extracting(c -> c.getProduct().getId()).containsExactly(a.getId(), b.getId());
    }

    @Test
    void testReassignProductMovesRows() {
        Product x = product("X");
        Product y = product("Y");
        Order order = order("O-1");
        MasterUnitShortage first = shortage(line(order, OrderStatus.PAID, null), x, 1);
        MasterUnitShortage second = shortage(line(order, OrderStatus.PAID, null), x, 2);
        em.flush();

        int moved = shortageRepository.reassignProduct(y, x.getId());
        em.clear();

        assertThat(moved).isEqualTo(2);
        assertThat(em.find(MasterUnitShortage.class, first.getId()).getProduct().getId()).isEqualTo(y.getId());
        assertThat(em.find(MasterUnitShortage.class, second.getId()).getProduct().getId()).isEqualTo(y.getId());
    }

    @Test
    void testFindUnshippedWithLineSkipsShippedAndLoadsSeller() {
        Product water = product("생수");
        Order order = order("O-1");
        OrderLine paid = line(order, OrderStatus.PAID, null);
        shortage(paid, water, 1);
        shortage(line(order, OrderStatus.SHIPPED, null), water, 1);
        OrderLine empty = line(order, null, null);
        shortage(empty, water, 1);
        em.flush();
        em.clear();

        List<MasterUnitShortage> rows = shortageRepository.findUnshippedWithLine(OPEN);

        assertThat(rows).extracting(s -> s.getOrderLine().getId())
                .containsExactlyInAnyOrder(paid.getId(), empty.getId());
        MasterUnitShortage row = rows.get(0);
        assertThat(row.getOrderLine().getOrder().getExternalOrderId()).isEqualTo("O-1");
        assertThat(row.getOrderLine().getOrder().getMarketplaceAccount().getSeller().getSellerName())
                .isEqualTo("셀러A");
        assertThat(row.getProduct().getProductName()).isEqualTo("생수");
    }

    @Test
    void testFindUnshippedByMasterIdsFollowsListingOption() {
        Product water = product("생수");
        ProductListingOption m1Option = listingOptionOfNewMaster("M1");
        ProductListingOption m2Option = listingOptionOfNewMaster("M2");
        Long m1Id = m1Option.getMasterProductOption().getMasterProduct().getId();
        Order order = order("O-1");
        OrderLine a = line(order, OrderStatus.PAID, m1Option);
        shortage(a, water, 1);
        shortage(line(order, OrderStatus.PAID, m2Option), water, 1);
        shortage(line(order, OrderStatus.SHIPPED, m1Option), water, 1);
        em.flush();
        em.clear();

        List<MasterUnitShortage> rows = shortageRepository.findUnshippedByMasterIds(OPEN, List.of(m1Id));

        assertThat(rows).extracting(s -> s.getOrderLine().getId()).containsExactly(a.getId());
    }

    @Test
    void testFindUnshippedWithoutListingOptionKeepsEmptyLinkOnly() {
        Product water = product("생수");
        ProductListingOption listingOption = listingOptionOfNewMaster("M1");
        Order order = order("O-1");
        OrderLine a = line(order, OrderStatus.PAID, null);
        shortage(a, water, 1);
        shortage(line(order, OrderStatus.PAID, listingOption), water, 1);
        em.flush();
        em.clear();

        List<MasterUnitShortage> rows = shortageRepository.findUnshippedWithoutListingOption(OPEN);

        assertThat(rows).extracting(s -> s.getOrderLine().getId()).containsExactly(a.getId());
    }
}
