package com.pms.repository;

import com.pms.common.TestJpaConfig;
import com.pms.domain.MasterProduct;
import com.pms.domain.MasterStockState;
import com.pms.domain.Platform;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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

        assertThat(repository.findAllScoped(MasterStockState.PARTIAL, PageRequest.of(0, 25)).getContent())
                .extracting(MasterProduct::getName).containsExactly("나");
        assertThat(repository.findAllScoped(null, PageRequest.of(0, 25)).getTotalElements()).isEqualTo(3);
    }

    @Test
    void searchPage_stockStateAndKeywordTogether() {
        em.persist(master("커피 품절", MasterStockState.SOLD_OUT));
        em.persist(master("커피 판매", MasterStockState.IN_STOCK));
        em.persist(master("녹차 품절", MasterStockState.SOLD_OUT));
        em.flush();

        Page<MasterProduct> hits = repository.searchPage("커피", MasterStockState.SOLD_OUT, PageRequest.of(0, 25));

        assertThat(hits.getContent()).extracting(MasterProduct::getName).containsExactly("커피 품절");
        assertThat(hits.getTotalElements()).isEqualTo(1);
    }

    @Test
    void countByStockState_groupsByState() {
        em.persist(master("가", MasterStockState.IN_STOCK));
        em.persist(master("나", MasterStockState.IN_STOCK));
        em.persist(master("다", MasterStockState.SOLD_OUT));
        em.flush();

        assertThat(toCounts(repository.countByStockState()))
                .isEqualTo(Map.of(MasterStockState.IN_STOCK, 2L, MasterStockState.SOLD_OUT, 1L));
    }

    @Test
    void countByStockStateMatching_countsOnlyMatches() {
        em.persist(master("커피 품절", MasterStockState.SOLD_OUT));
        em.persist(master("커피 판매", MasterStockState.IN_STOCK));
        em.persist(master("녹차 품절", MasterStockState.SOLD_OUT));
        em.flush();

        assertThat(toCounts(repository.countByStockStateMatching("커피")))
                .isEqualTo(Map.of(MasterStockState.SOLD_OUT, 1L, MasterStockState.IN_STOCK, 1L));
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

    private static Map<MasterStockState, Long> toCounts(List<Object[]> rows) {
        Map<MasterStockState, Long> counts = new HashMap<>();
        for (Object[] row : rows) {
            counts.put((MasterStockState) row[0], (Long) row[1]);
        }
        return counts;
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
