package com.pms.service.masterstock;

import com.pms.dto.request.MasterChannelReleaseRequest;
import com.pms.dto.request.MasterStockModeRequest;
import com.pms.dto.request.MasterUnitStockRequest;
import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.MasterStockResult;
import com.pms.dto.response.MasterUnitStockResponse;

import java.util.List;

/**
 * Master sold-out · release · unit stock · stock mode (FEATURE_2612_03 / E1~E6, PLAN §3-5).
 *
 * <p>Every write saves in one transaction, then sends the channel options whose market value moved
 * ({@code ChannelStockPushService.push}) after the commit — a market refusal never undoes the save (D9).</p>
 */
public interface MasterStockService {

    /** E1: sells out every given master (all or nothing — an unknown id is a 404 for the whole request, R15). */
    MasterStockBatchResponse soldOut(List<Long> masterIds);

    /** E2: releases every given master; an ACTUAL master becomes ALWAYS_STOCKED in the same save (FEATURE_2612_04 / D4). A master no longer sold out rejects the whole request (409, D20 · D24). */
    MasterStockBatchResponse release(List<Long> masterIds);

    /** E3: the component unit stocks and intake balances (R14). */
    MasterUnitStockResponse getUnitStocks(Long masterId);

    /** E4: saves the unit stock and recomputes (R6). Without release the master must be ACTUAL; with release an ALWAYS_STOCKED master becomes ACTUAL in the same save (FEATURE_2612_04 / D14) and a master no longer sold out is a 409 (D20). */
    MasterStockResult saveUnitStocks(Long masterId, MasterUnitStockRequest request);

    /** E5: switches the stock mode (R8). */
    MasterStockResult changeStockMode(Long masterId, MasterStockModeRequest request);

    /** E6: releases one channel listing of the master (R7); a channel no longer sold out is a 409 (FEATURE_2612_04 / D23 · D24). */
    MasterStockResult releaseChannel(Long masterId, Long listingId, MasterChannelReleaseRequest request);
}
