package com.pms.service.listing;

import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterSaleStatus;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;

/**
 * Stock-quantity resolution for options (FEATURE_2608_06 / 102). The single place that knows the rule: a stopped
 * master = 0 (FEATURE_2612_17 / D10), else {@code channel ?? master ?? 9999}. {@link #resolve} callers: the payload
 * builders of the four listing adapters (Coupang, 11st, ESM, LotteON) and the stock push after a save
 * (ChannelStockPushServiceImpl, plus MasterChannelStocks.marketStocks / allMarketStocks, which pick the options to
 * send — FEATURE_2611_19). {@link #ceiling} callers: the per-channel stock write (ceiling validation), the
 * master-save clamp, and the matrix/option responses (maxStock).
 *
 * <p>⚠️ Keep it stateless and logic-free — a follow-up may turn the master value from "typed in by hand" into
 * a computed one (per-product / per-seller stock), and one source keeps these callers from drifting.</p>
 */
public final class ListingStockPolicy {

    /**
     * Fallback when neither the channel nor the master option carries a stock value (Coupang's cap is 99999).
     * ⚠️ Do NOT remove this fallback: every pre-102 option row is null, so dropping it would push every
     * re-registered product as sold out.
     */
    public static final int DEFAULT_STOCK_QUANTITY = 9999;

    private ListingStockPolicy() {
    }

    /**
     * Upper bound for a channel override = the master option's stock, or {@link #DEFAULT_STOCK_QUANTITY} when
     * the master leaves it unset. ⚠️ {@code master == null} is a normal input (a renamed/legacy channel option
     * that matches no master option), not an error → 9999.
     */
    public static int ceiling(MasterProductOption master) {
        return master == null || master.getStockQuantity() == null
                ? DEFAULT_STOCK_QUANTITY
                : master.getStockQuantity();
    }

    /**
     * Value actually pushed to the market = 0 when the master is stopped (FEATURE_2612_17 / D10) or the channel option
     * is paused (FEATURE_2612_13 / D62), else channel override ?? master default ?? {@link #DEFAULT_STOCK_QUANTITY}.
     * Every argument may be null; a null sale status counts as SELLING. ⚠️ 0 is a real value (sold out), never treated
     * as "unset".
     */
    public static int resolve(ProductListingOption channel, MasterProductOption master, MasterSaleStatus saleStatus) {
        if (saleStatus == MasterSaleStatus.STOPPED) {
            return 0;
        }
        if (channel != null && channel.getSalePause() != null) {
            return 0;
        }
        if (channel != null && channel.getStockQuantity() != null) {
            return channel.getStockQuantity();
        }
        return ceiling(master);
    }

    /**
     * Sale status of the listing's master — the third argument of {@link #resolve}; null without a listing or master.
     * ⚠️ Follows the LAZY master: call it inside the transaction that read the listing.
     */
    public static MasterSaleStatus saleStatusOf(ProductListing listing) {
        return listing == null || listing.getMasterProduct() == null
                ? null
                : listing.getMasterProduct().getSaleStatus();
    }
}
