package com.pms.service;

import com.pms.dto.request.MarketDirectInvoiceRequest;

/**
 * Real invoice registration of a market-direct Coupang bundle (FEATURE_2612_02 D10 · D20).
 */
public interface MarketDirectInvoiceService {

    /**
     * Registers the real invoice of a Coupang bundle whose representative is 777777777777 and flags it market-direct;
     * Coupang is not called (FEATURE_2612_02 D10 · D20).
     */
    void register(MarketDirectInvoiceRequest request);
}
