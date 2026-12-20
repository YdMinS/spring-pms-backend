package com.pms.service.masterstock;

import com.pms.common.TestJpaConfig;
import com.pms.domain.ListingStatus;
import com.pms.domain.MasterProduct;
import com.pms.domain.MasterStockState;
import com.pms.domain.Platform;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.SalePause;
import com.pms.domain.Seller;
import com.pms.dto.response.SoldOutChannelLine;
import com.pms.repository.MasterProductRepository;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestConstructor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** {@link MasterStockStateReader} against a real DB (FEATURE_2612_16 / D6 · D9). */
@DataJpaTest
@ActiveProfiles("test")
@Import({TestJpaConfig.class, MasterStockStateReader.class})
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class MasterStockStateReaderTest {

    private final MasterStockStateReader reader;
    private final MasterProductRepository masterProductRepository;
    private final TestEntityManager em;

    MasterStockStateReaderTest(MasterStockStateReader reader, MasterProductRepository masterProductRepository,
                               TestEntityManager em) {
        this.reader = reader;
        this.masterProductRepository = masterProductRepository;
        this.em = em;
    }

    @Test
    void states_givesEveryIdOneState() {
        Seller seller = seller();
        MasterProduct a = master("가");
        MasterProduct b = master("나");
        options(listing(b, seller, Platform.COUPANG, ListingStatus.SELLING), 0, null);
        MasterProduct c = master("다");
        options(listing(c, seller, Platform.COUPANG, ListingStatus.SELLING), 0);
        em.flush();

        assertThat(reader.states(List.of(a.getId(), b.getId(), c.getId()))).isEqualTo(Map.of(
                a.getId(), MasterStockState.IN_STOCK,
                b.getId(), MasterStockState.PARTIAL,
                c.getId(), MasterStockState.SOLD_OUT));
    }

    /** FEATURE_2612_17 / D8: a person's stop wins over the sold-out state. */
    @Test
    void states_stoppedWinsOverSoldOut() {
        MasterProduct a = master("가");
        options(listing(a, seller(), Platform.COUPANG, ListingStatus.SELLING), 0);
        em.flush();
        masterProductRepository.updateSaleStatus(a.getId(), "STOPPED");

        assertThat(reader.states(List.of(a.getId()))).isEqualTo(Map.of(a.getId(), MasterStockState.STOPPED));
    }

    @Test
    void soldOutChannels_countsActiveOptionsPerListing() {
        Seller seller = seller();
        MasterProduct a = master("가");
        ProductListing coupang = listing(a, seller, Platform.COUPANG, ListingStatus.SELLING);
        options(coupang, 0, null, 3);
        em.persist(option(coupang, 0).active(false).build());
        options(listing(a, seller, Platform.NAVER, ListingStatus.SELLING), (Integer) null);
        em.flush();

        assertThat(reader.soldOutChannels(List.of(a.getId()))).isEqualTo(Map.of(
                a.getId(), List.of(new SoldOutChannelLine(coupang.getId(), "COUPANG", "셀러A", 3, 1))));
    }

    @Test
    void soldOutChannels_listsEveryChannelInListingIdOrder() {
        Seller seller = seller();
        MasterProduct a = master("가");
        ProductListing coupang = listing(a, seller, Platform.COUPANG, ListingStatus.SELLING);
        options(coupang, 0, 5);
        ProductListing naver = listing(a, seller, Platform.NAVER, ListingStatus.SELLING);
        em.persist(option(naver, 5).salePause(SalePause.CHANNEL).build());
        options(listing(a, seller, Platform.ELEVENST, ListingStatus.DRAFT), 0);
        em.flush();

        assertThat(reader.soldOutChannels(List.of(a.getId())).get(a.getId())).containsExactly(
                new SoldOutChannelLine(coupang.getId(), "COUPANG", "셀러A", 2, 1),
                new SoldOutChannelLine(naver.getId(), "NAVER", "셀러A", 1, 1));
    }

    @Test
    void soldOutChannels_leavesOutMastersWithoutOne() {
        MasterProduct a = master("가");
        options(listing(a, seller(), Platform.COUPANG, ListingStatus.SELLING), (Integer) null);
        em.flush();

        assertThat(reader.soldOutChannels(List.of(a.getId()))).isEmpty();
    }

    @Test
    void emptyIds_giveEmptyMaps() {
        assertThat(reader.states(List.of())).isEmpty();
        assertThat(reader.soldOutChannels(List.of())).isEmpty();
    }

    // ---- fixtures ----

    private MasterProduct master(String name) {
        return em.persist(MasterProduct.builder()
                .name(name).active(true).stockState(MasterStockState.IN_STOCK).build());
    }

    private Seller seller() {
        return em.persist(Seller.builder().sellerName("셀러A").businessRegistration("111-11-11111").build());
    }

    private ProductListing listing(MasterProduct master, Seller seller, Platform platform, ListingStatus status) {
        return em.persist(ProductListing.builder()
                .seller(seller).platform(platform).name(master.getName()).masterProduct(master).status(status).build());
    }

    /** An active, unpaused channel option without a master option. */
    private static ProductListingOption.ProductListingOptionBuilder option(ProductListing cell, Integer stock) {
        return ProductListingOption.builder()
                .productListing(cell).optionName("옵션").sellingPrice(new BigDecimal("10000")).stockQuantity(stock);
    }

    /** One active option per stock. */
    private void options(ProductListing cell, Integer... stocks) {
        for (Integer stock : stocks) {
            em.persist(option(cell, stock).build());
        }
    }
}
