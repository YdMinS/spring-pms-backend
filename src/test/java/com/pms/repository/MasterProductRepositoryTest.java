package com.pms.repository;

import com.pms.common.TestJpaConfig;
import com.pms.domain.ListingStatus;
import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterSaleStatus;
import com.pms.domain.MasterStockState;
import com.pms.domain.Platform;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.SalePause;
import com.pms.domain.Seller;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link MasterProductRepository#searchPage} against a real DB (FEATURE_2608_06 / 110,
 * FEATURE_2609_60).
 *
 * <p>The search is one JPQL that ORs three things: the master name
 * ({@code lower(...) like lower(concat('%', :keyword, '%'))}) and two exact id matches reached through
 * correlated {@code exists} subqueries. Case folding, the correlation and the
 * "one row per master" guarantee only prove themselves in real SQL, so a mocked service test cannot
 * cover them.</p>
 */
@DataJpaTest
@ActiveProfiles("test")
@Import(TestJpaConfig.class)
class MasterProductRepositoryTest {

    @Autowired private MasterProductRepository repository;
    @Autowired private TestEntityManager em;
    @Autowired private ProductListingOptionRepository listingOptionRepository;

    @Test
    void searchPage_matchesPartialCaseInsensitive() {
        // Do NOT set tenantId: @TenantId stamps it (NO_TENANT in this slice) and filters reads with the same value.
        em.persist(MasterProduct.builder().name("커피A").active(true).build());
        em.persist(MasterProduct.builder().name("디카페인 커피").active(true).build());
        em.persist(MasterProduct.builder().name("KOFFEE Blend").active(true).build());
        em.flush();

        Page<MasterProduct> hits = repository.searchPage("커피", null, PageRequest.of(0, 25));
        assertThat(hits.getTotalElements()).isEqualTo(2);
        assertThat(hits.getContent()).extracting(MasterProduct::getName)
                .containsExactlyInAnyOrder("커피A", "디카페인 커피");

        // Case-insensitive both ways: a lowercase keyword matches an uppercase name.
        assertThat(repository.searchPage("koffee", null, PageRequest.of(0, 25)).getContent())
                .extracting(MasterProduct::getName).containsExactly("KOFFEE Blend");
    }

    /** 2609_72/D1-a: 비활성 개념이 없어졌다 — 옛 {@code active=false} 행도 검색에 그대로 나온다. */
    @Test
    void searchPage_includesInactive() {
        em.persist(MasterProduct.builder().name("커피 활성").active(true).build());
        em.persist(MasterProduct.builder().name("커피 옛비활성").active(false).build());
        em.flush();

        Page<MasterProduct> hits = repository.searchPage("커피", null, PageRequest.of(0, 25));

        assertThat(hits.getContent()).extracting(MasterProduct::getName)
                .containsExactlyInAnyOrder("커피 활성", "커피 옛비활성");
    }

    @Test
    void searchPage_matchesPlatformProductId() {
        givenMasterWithListing(true);

        Page<MasterProduct> hits = repository.searchPage("1234567", null, PageRequest.of(0, 25));

        assertThat(hits.getContent()).extracting(MasterProduct::getName).containsExactly("생수 2L");
    }

    @Test
    void searchPage_matchesPlatformOptionId() {
        givenMasterWithListing(true);

        Page<MasterProduct> hits = repository.searchPage("8123456789", null, PageRequest.of(0, 25));

        assertThat(hits.getContent()).extracting(MasterProduct::getName).containsExactly("생수 2L");
    }

    @Test
    void searchPage_exactMatchOnly() {
        givenMasterWithListing(true);

        // A numeric id under `like %..%` would drag in every longer id that merely contains it (D2).
        assertThat(repository.searchPage("812", null, PageRequest.of(0, 25)).getContent()).isEmpty();
        assertThat(repository.searchPage("123", null, PageRequest.of(0, 25)).getContent()).isEmpty();
    }

    @Test
    void searchPage_matchesInactiveOption() {
        // "Which master owns this id" is not "is it selling" (D4) — an inactive option still matches.
        givenMasterWithListing(false);

        Page<MasterProduct> hits = repository.searchPage("8123456789", null, PageRequest.of(0, 25));

        assertThat(hits.getContent()).extracting(MasterProduct::getName).containsExactly("생수 2L");
    }

    @Test
    void searchPage_returnsMasterOnceWhenTwoOptionsShareTheId() {
        // platform_option_id carries no unique constraint and duplicates really exist
        // (079-order-line-listing-option.yaml works around them with MIN(plo.id)). `exists` must not
        // multiply the master — a `join` would return it twice and break the page count.
        ProductListing cell = givenMasterWithListing(true);
        em.persist(ProductListingOption.builder()
                .productListing(cell).optionName("12입")
                .sellingPrice(new BigDecimal("18000")).platformOptionId("8123456789").build());
        em.flush();

        Page<MasterProduct> hits = repository.searchPage("8123456789", null, PageRequest.of(0, 25));

        assertThat(hits.getTotalElements()).isEqualTo(1);
    }

    // ------------------------------------------------------------- sold-out state (FEATURE_2612_04)

    @Test
    void findAllScoped_filtersByStockState() {
        em.persist(master("가", MasterStockState.IN_STOCK));
        em.persist(master("나", MasterStockState.PARTIAL));
        em.persist(master("다", MasterStockState.SOLD_OUT));
        em.flush();

        assertThat(repository.findAllScoped("PARTIAL", PageRequest.of(0, 25)).getContent())
                .extracting(MasterProduct::getName).containsExactly("나");
        assertThat(repository.findAllScoped(null, PageRequest.of(0, 25)).getTotalElements()).isEqualTo(3);
    }

    @Test
    void searchPage_stockStateAndKeywordTogether() {
        em.persist(master("커피 품절", MasterStockState.SOLD_OUT));
        em.persist(master("커피 판매", MasterStockState.IN_STOCK));
        em.persist(master("녹차 품절", MasterStockState.SOLD_OUT));
        em.flush();

        Page<MasterProduct> hits = repository.searchPage("커피", "SOLD_OUT", PageRequest.of(0, 25));

        assertThat(hits.getContent()).extracting(MasterProduct::getName).containsExactly("커피 품절");
        assertThat(hits.getTotalElements()).isEqualTo(1);
    }

    @Test
    void countByStockState_countsOneState() {
        em.persist(master("가", MasterStockState.IN_STOCK));
        em.persist(master("나", MasterStockState.IN_STOCK));
        em.persist(master("다", MasterStockState.SOLD_OUT));
        em.flush();

        assertThat(repository.countByStockState("IN_STOCK")).isEqualTo(2);
        assertThat(repository.countByStockState("PARTIAL")).isZero();
        assertThat(repository.countByStockState("SOLD_OUT")).isEqualTo(1);
    }

    @Test
    void countByStockStateMatching_countsOnlyMatches() {
        em.persist(master("커피 품절", MasterStockState.SOLD_OUT));
        em.persist(master("커피 판매", MasterStockState.IN_STOCK));
        em.persist(master("녹차 품절", MasterStockState.SOLD_OUT));
        em.flush();

        assertThat(repository.countByStockStateMatching("커피", "SOLD_OUT")).isEqualTo(1);
        assertThat(repository.countByStockStateMatching("커피", "IN_STOCK")).isEqualTo(1);
        assertThat(repository.countByStockStateMatching("커피", "PARTIAL")).isZero();
    }

    // ------------------------------------------------------------- computed state (FEATURE_2612_16 / D9)

    @Test
    void findAllScoped_channelZeroOptionIsPartial() {
        Seller seller = seller();
        MasterProduct a = em.persist(master("가", MasterStockState.IN_STOCK));
        options(listing(a, seller, Platform.COUPANG, ListingStatus.SELLING), 0, null);
        MasterProduct b = em.persist(master("나", MasterStockState.IN_STOCK));
        options(listing(b, seller, Platform.COUPANG, ListingStatus.SELLING), 0);
        options(listing(b, seller, Platform.NAVER, ListingStatus.SELLING), (Integer) null);
        em.flush();

        assertThat(tab("PARTIAL")).containsExactlyInAnyOrder("가", "나");
        assertThat(tab("IN_STOCK")).isEmpty();
    }

    @Test
    void findAllScoped_everyCountedOptionZeroIsSoldOut() {
        Seller seller = seller();
        MasterProduct a = em.persist(master("가", MasterStockState.IN_STOCK));
        options(listing(a, seller, Platform.COUPANG, ListingStatus.SELLING), 0);
        options(listing(a, seller, Platform.NAVER, ListingStatus.SELLING), 0);
        MasterProduct b = em.persist(master("나", MasterStockState.SOLD_OUT));
        options(listing(b, seller, Platform.COUPANG, ListingStatus.SELLING), (Integer) null);
        MasterProduct c = em.persist(master("다", MasterStockState.PARTIAL));
        options(listing(c, seller, Platform.COUPANG, ListingStatus.SELLING), 0);
        em.flush();

        assertThat(tab("SOLD_OUT")).containsExactlyInAnyOrder("가", "나", "다");
        assertThat(tab("PARTIAL")).isEmpty();
    }

    @Test
    void findAllScoped_draftListingIsNotCounted() {
        Seller seller = seller();
        MasterProduct a = em.persist(master("가", MasterStockState.IN_STOCK));
        options(listing(a, seller, Platform.COUPANG, ListingStatus.SELLING), 0);
        options(listing(a, seller, Platform.NAVER, ListingStatus.DRAFT), (Integer) null);
        MasterProduct b = em.persist(master("나", MasterStockState.IN_STOCK));
        options(listing(b, seller, Platform.COUPANG, ListingStatus.DRAFT), 0);
        em.flush();

        assertThat(tab("SOLD_OUT")).containsExactly("가");
        assertThat(tab("IN_STOCK")).containsExactly("나");
    }

    @Test
    void findAllScoped_inactiveOptionIsNotCounted() {
        MasterProduct a = em.persist(master("가", MasterStockState.IN_STOCK));
        ProductListing cell = listing(a, seller(), Platform.COUPANG, ListingStatus.SELLING);
        options(cell, 0);
        em.persist(option(cell, null).active(false).build());
        em.flush();

        assertThat(tab("SOLD_OUT")).containsExactly("가");
    }

    @Test
    void findAllScoped_pausedOptionIsZero() {
        MasterProduct a = em.persist(master("가", MasterStockState.IN_STOCK));
        ProductListing cell = listing(a, seller(), Platform.COUPANG, ListingStatus.SELLING);
        em.persist(option(cell, 5).salePause(SalePause.CHANNEL).build());
        options(cell, 5);
        em.flush();

        assertThat(tab("PARTIAL")).containsExactly("가");
    }

    @Test
    void findAllScoped_emptyChannelStockFollowsTheMasterOption() {
        Seller seller = seller();
        MasterProduct a = em.persist(master("가", MasterStockState.IN_STOCK));
        MasterProductOption masterOption = em.persist(MasterProductOption.builder()
                .masterProduct(a).name("6입").stockQuantity(0).build());
        em.persist(option(listing(a, seller, Platform.COUPANG, ListingStatus.SELLING), null)
                .masterProductOption(masterOption).build());
        MasterProduct b = em.persist(master("나", MasterStockState.IN_STOCK));
        options(listing(b, seller, Platform.COUPANG, ListingStatus.SELLING), (Integer) null);
        em.flush();

        assertThat(tab("SOLD_OUT")).containsExactly("가");
        assertThat(tab("IN_STOCK")).containsExactly("나");
    }

    @Test
    void searchPage_channelSoldOutMasterIsFoundInItsTab() {
        Seller seller = seller();
        for (String name : List.of("커피 채널품절", "녹차 채널품절")) {
            MasterProduct master = em.persist(master(name, MasterStockState.IN_STOCK));
            options(listing(master, seller, Platform.COUPANG, ListingStatus.SELLING), 0, null);
        }
        em.flush();

        Page<MasterProduct> hits = repository.searchPage("커피", "PARTIAL", PageRequest.of(0, 25));

        assertThat(hits.getContent()).extracting(MasterProduct::getName).containsExactly("커피 채널품절");
        assertThat(hits.getTotalElements()).isEqualTo(1);
    }

    @Test
    void countByStockState_tabsNeverOverlap() {
        Seller seller = seller();
        em.persist(master("가", MasterStockState.IN_STOCK));
        MasterProduct b = em.persist(master("나", MasterStockState.IN_STOCK));
        options(listing(b, seller, Platform.COUPANG, ListingStatus.SELLING), 0, null);
        MasterProduct c = em.persist(master("다", MasterStockState.IN_STOCK));
        options(listing(c, seller, Platform.COUPANG, ListingStatus.SELLING), 0);
        em.flush();

        assertThat(repository.countByStockState("IN_STOCK")).isEqualTo(1);
        assertThat(repository.countByStockState("PARTIAL")).isEqualTo(1);
        assertThat(repository.countByStockState("SOLD_OUT")).isEqualTo(1);
    }

    @Test
    void updateStockState_writesTheColumn() {
        Long id = em.persist(master("가", MasterStockState.IN_STOCK)).getId();
        em.flush();

        repository.updateStockState(id, "SOLD_OUT");
        em.clear();

        MasterProduct found = em.find(MasterProduct.class, id);
        assertThat(found.getStockState()).isEqualTo(MasterStockState.SOLD_OUT);
        assertThat(found.getName()).isEqualTo("가");
    }

    @Test
    void findStockStatesByIdIn_readsTheDatabaseNotTheManagedEntity() {
        Long id = em.persist(master("가", MasterStockState.IN_STOCK)).getId();
        em.flush();

        repository.updateStockState(id, "SOLD_OUT");
        List<Object[]> rows = repository.findStockStatesByIdIn(List.of(id));

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsExactly(id, MasterStockState.SOLD_OUT);
        // The managed entity keeps the old value — only the scalar read sees the new one.
        assertThat(em.find(MasterProduct.class, id).getStockState()).isEqualTo(MasterStockState.IN_STOCK);
    }

    // ------------------------------------------------------------- sale status (FEATURE_2612_17 / D8 · D9)

    @Test
    void stoppedMasters_areOnlyInTheStoppedTab() {
        Long a = em.persist(master("가", MasterStockState.SOLD_OUT)).getId();
        Long b = em.persist(master("나", MasterStockState.PARTIAL)).getId();
        Long c = em.persist(master("다", MasterStockState.IN_STOCK)).getId();
        em.persist(master("라", MasterStockState.SOLD_OUT));
        em.flush();
        List.of(a, b, c).forEach(id -> repository.updateSaleStatus(id, "STOPPED"));

        assertThat(tab("STOPPED")).containsExactlyInAnyOrder("가", "나", "다");
        assertThat(tab("SOLD_OUT")).containsExactly("라");
        assertThat(tab("PARTIAL")).isEmpty();
        assertThat(tab("IN_STOCK")).isEmpty();
        assertThat(repository.countByStockState(null)).isEqualTo(4);
    }

    @Test
    void updateSaleStatus_writesOnlyThatColumn() {
        Long id = em.persist(master("가", MasterStockState.SOLD_OUT)).getId();
        em.flush();

        repository.updateSaleStatus(id, "STOPPED");
        em.clear();

        MasterProduct found = em.find(MasterProduct.class, id);
        assertThat(found.getSaleStatus()).isEqualTo(MasterSaleStatus.STOPPED);
        assertThat(found.getStockState()).isEqualTo(MasterStockState.SOLD_OUT);
        assertThat(found.getName()).isEqualTo("가");
    }

    @Test
    void findIdsBySaleStatus_readsTheDatabaseNotTheManagedEntity() {
        Long a = em.persist(master("가", MasterStockState.IN_STOCK)).getId();
        Long b = em.persist(master("나", MasterStockState.IN_STOCK)).getId();
        em.flush();

        repository.updateSaleStatus(a, "STOPPED");

        assertThat(repository.findIdsBySaleStatus(List.of(a, b), MasterSaleStatus.STOPPED)).containsExactly(a);
        assertThat(em.find(MasterProduct.class, a).getSaleStatus()).isEqualTo(MasterSaleStatus.SELLING);
    }

    @Test
    void save_detachedMasterKeepsTheSaleStatus() {
        MasterProduct detached = em.persist(master("가", MasterStockState.IN_STOCK));
        em.flush();
        em.clear();
        repository.updateSaleStatus(detached.getId(), "STOPPED");

        repository.save(detached.toBuilder().name("나").build());
        em.flush();
        em.clear();

        MasterProduct found = em.find(MasterProduct.class, detached.getId());
        assertThat(found.getName()).isEqualTo("나");
        assertThat(found.getSaleStatus()).isEqualTo(MasterSaleStatus.STOPPED);
    }

    @Test
    void findActiveStocksByListingId_readsOnlyActiveOptions() {
        ProductListing cell = givenMasterWithListing(true);
        em.persist(ProductListingOption.builder()
                .productListing(cell).optionName("12입").active(false).stockQuantity(0)
                .sellingPrice(new BigDecimal("10000")).build());
        em.persist(ProductListingOption.builder()
                .productListing(cell).optionName("24입").active(true).stockQuantity(3)
                .sellingPrice(new BigDecimal("10000")).build());
        em.flush();

        assertThat(listingOptionRepository.findActiveStocksByListingId(cell.getId()))
                .containsExactlyInAnyOrder(null, 3);
    }

    private static MasterProduct master(String name, MasterStockState state) {
        return MasterProduct.builder().name(name).active(true).stockState(state).build();
    }

    /** Names of the masters in one tab. */
    private List<String> tab(String stockState) {
        return repository.findAllScoped(stockState, PageRequest.of(0, 25)).getContent().stream()
                .map(MasterProduct::getName).toList();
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

    /**
     * One master that owns a cell + option, plus a second master with no listing at all.
     *
     * <p>🔴 The listing-less "other master" is not optional. With a single master in the table the
     * correlation ({@code l.masterProduct = m}) could be deleted and every id test would still pass:
     * "return everything" and "return one row" would be indistinguishable. That is precisely this
     * query's worst failure mode (any id returns the whole list).</p>
     */
    private ProductListing givenMasterWithListing(boolean optionActive) {
        Seller seller = em.persist(Seller.builder()
                .sellerName("셀러A").businessRegistration("111-11-11111").build());
        MasterProduct master = em.persist(MasterProduct.builder().name("생수 2L").active(true).build());
        ProductListing cell = em.persist(ProductListing.builder()
                .seller(seller).platform(Platform.COUPANG).name("생수 2L")
                .masterProduct(master).platformProductId("1234567").build());
        em.persist(ProductListingOption.builder()
                .productListing(cell).optionName("6입").active(optionActive)
                .sellingPrice(new BigDecimal("10000")).platformOptionId("8123456789").build());

        em.persist(MasterProduct.builder().name("생수 500ml").active(true).build());
        em.flush();
        return cell;
    }
}
