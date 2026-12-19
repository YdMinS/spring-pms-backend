package com.pms.repository;

import com.pms.common.TestJpaConfig;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductOption;
import com.pms.domain.Order;
import com.pms.domain.OrderCancelAction;
import com.pms.domain.OrderLine;
import com.pms.domain.OrderStatus;
import com.pms.domain.Platform;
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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The cancel-requested accounts of a master against a real DB (FEATURE_2612_12 / D29 · R6).
 *
 * <p>The receipt type · line quantity conditions and the listing option → master option join live in JPQL, so mocks
 * cannot prove them.</p>
 */
@DataJpaTest
@ActiveProfiles("test")
@Import({TestJpaConfig.class, AesAttributeConverter.class})
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class OrderCancelActionCancelRequestedQueryTest {

    private static final LocalDateTime ORDERED_AT = LocalDateTime.of(2026, 12, 19, 10, 0);

    private final OrderCancelActionRepository orderCancelActionRepository;
    private final TestEntityManager em;

    private Seller seller;
    private Long accountA;
    private Long accountB;
    private Long accountC;
    private Long accountD;
    private Long masterM;
    private Long masterM2;

    OrderCancelActionCancelRequestedQueryTest(OrderCancelActionRepository orderCancelActionRepository,
                                              TestEntityManager em) {
        this.orderCancelActionRepository = orderCancelActionRepository;
        this.em = em;
    }

    /**
     * Accounts A (Coupang) · B (11st) · C (LotteON) · D (Coupang) · E (Coupang), one order each · master M (listing
     * option P) · master M2 (listing option P2) · lines L1 ~ L7 and their cancel records = the R6 table.
     */
    @BeforeEach
    void setUp() {
        seller = em.persist(Seller.builder().sellerName("셀러A").businessRegistration("111-11-11111").build());
        MarketplaceAccount a = MarketplaceAccountFixture.coupangAccount(em, seller);
        MarketplaceAccount b = em.persist(MarketplaceAccount.builder()
                .seller(seller).platform(Platform.ELEVENST).isActive(true).build());
        MarketplaceAccount c = em.persist(MarketplaceAccount.builder()
                .seller(seller).platform(Platform.LOTTEON).isActive(true).build());
        MarketplaceAccount d = MarketplaceAccountFixture.coupangAccount(em, seller, "V2");
        MarketplaceAccount e = MarketplaceAccountFixture.coupangAccount(em, seller, "V3");
        accountA = a.getId();
        accountB = b.getId();
        accountC = c.getId();
        accountD = d.getId();

        MasterProductOption m = masterOption("M");
        MasterProductOption m2 = masterOption("M2");
        masterM = m.getMasterProduct().getId();
        masterM2 = m2.getMasterProduct().getId();
        ProductListingOption p = listingOption(m);
        ProductListingOption p2 = listingOption(m2);

        Order orderA = order(a, "O-A");
        Order orderB = order(b, "O-B");
        Order orderC = order(c, "O-C");
        Order orderD = order(d, "O-D");
        Order orderE = order(e, "O-E");

        // L1: Coupang shipment stop, recorded twice, refund hold 1 → counts A.
        OrderLine l1 = line(orderA, p, 2, 0, 1);
        action(l1, true, "STOP_SHIPMENT");
        action(l1, true, "STOP_SHIPMENT");
        // L2: 11st sale refusal, nothing cancelled yet → counts B.
        action(line(orderB, p, 2, 0, 0), true, "ELEVENST_SALE_REFUSAL");
        // L3: LotteON seller cancel already read (cancel qty = order qty) → not counted.
        action(line(orderC, p, 1, 1, 0), true, "LOTTEON_SELLER_CANCEL");
        // L4: Coupang receipt type unread, refund hold 1 → counts D.
        action(line(orderD, p, 1, 0, 1), true, null);
        // L5: Coupang instant cancel → never counted.
        action(line(orderE, p, 1, 1, 0), true, "CANCEL");
        // L6: LotteON seller cancel failed → not counted.
        action(line(orderC, p, 1, 0, 0), false, "LOTTEON_SELLER_CANCEL");
        // L7: LotteON seller cancel on master M2 → counts C for M2 only.
        action(line(orderC, p2, 1, 0, 0), true, "LOTTEON_SELLER_CANCEL");
        em.flush();
        em.clear();
    }

    private MasterProductOption masterOption(String name) {
        MasterProduct master = em.persist(MasterProduct.builder().name(name).active(true).build());
        return em.persist(MasterProductOption.builder().masterProduct(master).name("기본").build());
    }

    private ProductListingOption listingOption(MasterProductOption masterOption) {
        MasterProduct master = masterOption.getMasterProduct();
        ProductListing cell = em.persist(ProductListing.builder()
                .seller(seller).platform(Platform.COUPANG).name(master.getName()).masterProduct(master).build());
        return em.persist(ProductListingOption.builder()
                .productListing(cell).masterProductOption(masterOption)
                .optionName("기본").sellingPrice(new BigDecimal("10000")).build());
    }

    private Order order(MarketplaceAccount account, String externalOrderId) {
        return em.persist(Order.builder()
                .marketplaceAccount(account).platform(account.getPlatform())
                .externalOrderId(externalOrderId).orderedAt(ORDERED_AT).build());
    }

    private OrderLine line(Order order, ProductListingOption listingOption, int orderQty, int cancelQty,
                           int holdQty) {
        return em.persist(OrderLine.builder()
                .order(order).productListingOption(listingOption).status(OrderStatus.PAID).itemName("생수")
                .orderQty(orderQty).cancelQty(cancelQty).holdQty(holdQty)
                .unitPrice(new BigDecimal("1000")).lineAmount(new BigDecimal("1000"))
                .discountAmount(BigDecimal.ZERO)
                .build());
    }

    private void action(OrderLine line, boolean succeeded, String receiptType) {
        em.persist(OrderCancelAction.builder()
                .orderLine(line).quantity(1).succeeded(succeeded).receiptType(receiptType).build());
    }

    @Test
    void testFindCancelRequestedAccountIdsKeepsUnreadSellerCancels() {
        assertThat(orderCancelActionRepository.findCancelRequestedAccountIds(masterM))
                .containsExactly(accountA, accountB, accountD);
    }

    @Test
    void testFindCancelRequestedAccountIdsFiltersByMaster() {
        assertThat(orderCancelActionRepository.findCancelRequestedAccountIds(masterM2))
                .containsExactly(accountC);
    }
}
