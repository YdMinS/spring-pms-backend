package com.pms.service.listing;

import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterSaleStatus;
import com.pms.domain.ProductListingOption;
import com.pms.domain.SalePause;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** FEATURE_2612_13 / D62: a paused channel option goes to the market as 0. */
class ListingStockPolicyTest {

    private static ProductListingOption channel(Integer stock, SalePause pause) {
        return ProductListingOption.builder().id(1L).optionName("1개").sellingPrice(BigDecimal.ZERO)
                .stockQuantity(stock).salePause(pause).build();
    }

    private static MasterProductOption master(Integer stock) {
        return MasterProductOption.builder().id(10L).name("1개").stockQuantity(stock).build();
    }

    @Test
    void testResolveReturnsZeroWhenPaused() {
        assertThat(ListingStockPolicy.resolve(channel(null, SalePause.CHANNEL), master(9), MasterSaleStatus.SELLING)).isZero();
    }

    @Test
    void testResolveKeepsChannelNumberWhenNotPaused() {
        assertThat(ListingStockPolicy.resolve(channel(3, null), master(9), MasterSaleStatus.SELLING)).isEqualTo(3);
    }

    /** FEATURE_2612_17 / D10: a stopped master is 0 whatever the stored numbers are; a null status counts as SELLING. */
    @Test
    void resolve_stoppedMasterIsZero() {
        assertThat(ListingStockPolicy.resolve(channel(3, null), master(9), MasterSaleStatus.STOPPED)).isZero();
        assertThat(ListingStockPolicy.resolve(channel(3, null), master(9), null)).isEqualTo(3);
    }
}
