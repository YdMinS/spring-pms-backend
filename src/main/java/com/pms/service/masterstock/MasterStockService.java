package com.pms.service.masterstock;

import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.MasterStockResult;
import com.pms.dto.response.ReleasePreviewResponse;
import com.pms.dto.response.SoldOutPreviewResponse;

import java.util.List;

/**
 * Master sold-out · release · channel pause (FEATURE_2612_03 / E1 · E2 · E6, FEATURE_2612_13 / E1P · E2P · E7) and the
 * sale stop · resume (FEATURE_2612_17).
 *
 * <p>Every write saves in one transaction, then sends the channel options whose market value moved
 * ({@code ChannelStockPushService.push}) after the commit — a market refusal never undoes the save (D9).</p>
 */
public interface MasterStockService {

    /**
     * E1: sells out every given master (all or nothing — an unknown id is a 404 for the whole request, R15). An ACTUAL
     * master is paused ({@code MASTER_SOLD_OUT}, FEATURE_2612_13 / D62 · D63) — its numbers stay.
     * A stopped master is a 409 (FEATURE_2612_17 / D12).
     */
    MasterStockBatchResponse soldOut(List<Long> masterIds);

    /** E1P: the actual-stock products still above 0 (D48) and the other masters sharing them (D74). */
    SoldOutPreviewResponse soldOutPreview(List<Long> masterIds);

    /**
     * E2: releases every given master. An ACTUAL master loses its {@code MASTER_SOLD_OUT} pauses ({@code CHANNEL} too
     * when {@code reviveChannelPauses}, D67) and is recomputed. A master no longer sold out rejects the whole request
     * (409, FEATURE_2612_04 / D20 · D24).
     */
    MasterStockBatchResponse release(List<Long> masterIds, boolean reviveChannelPauses);

    /** E2P: the channels of the masters holding a {@code CHANNEL} pause (D67). */
    ReleasePreviewResponse releasePreview(List<Long> masterIds);

    /**
     * FEATURE_2612_17 / D3 · D8: stops every given master — only sale_status changes, the stock numbers and pauses stay;
     * every market gets 0. One already stopped rejects the whole request (409, D16).
     */
    MasterStockBatchResponse stopSale(List<Long> masterIds);

    /**
     * FEATURE_2612_17 / D5 · D19: sets sale_status back to SELLING and runs the release (E2) in the same save. One not
     * stopped rejects the whole request (409, D16).
     */
    MasterStockBatchResponse resumeSale(List<Long> masterIds, boolean reviveChannelPauses);

    /**
     * E6: releases one channel listing of the master. ACTUAL = every pause of the channel cleared, then recomputed (D68);
     * nothing to release is a 409 (FEATURE_2612_04 / D23 · D24). A stopped master is a 409 (FEATURE_2612_17 / D12).
     */
    MasterStockResult releaseChannel(Long masterId, Long listingId);

    /** E7: pauses one channel listing of an ACTUAL master ({@code CHANNEL}, D68). A stopped master is a 409 (FEATURE_2612_17 / D12). */
    MasterStockResult pauseChannel(Long masterId, Long listingId);

    /**
     * E14: clears the sale pause of these channel options and recomputes their masters (D66 [다시 팔기]).
     * A stopped master is a 409 (FEATURE_2612_17 / D12).
     */
    MasterStockBatchResponse clearSalePauses(List<Long> listingOptionIds);
}
