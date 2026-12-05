package com.pms.dto.response;

import com.pms.domain.MasterProduct;
import com.pms.service.listing.StockPushLine;

import java.util.List;

/**
 * The result of one master's stock change (FEATURE_2612_03 / D13): what the market took, what was saved only, what was
 * refused (saved anyway, D9).
 *
 * @param notice always null since FEATURE_2612_04 / D10 (kept so the response shape stays)
 */
public record MasterStockResult(Long masterId, String masterName, String notice, int pushedCount, int savedOnlyCount,
                                int failedCount, List<MasterStockFailure> failures) {

    /** Counts the push lines of one master (PUSHED · SKIPPED · FAILED). */
    public static MasterStockResult of(MasterProduct master, String notice, List<StockPushLine> lines) {
        int pushed = (int) lines.stream().filter(l -> l.result() == StockPushLine.Result.PUSHED).count();
        int skipped = (int) lines.stream().filter(l -> l.result() == StockPushLine.Result.SKIPPED).count();
        List<MasterStockFailure> failures = lines.stream()
                .filter(l -> l.result() == StockPushLine.Result.FAILED)
                .map(l -> new MasterStockFailure(l.sellerName(), l.platform() == null ? null : l.platform().name(),
                        l.optionName(), l.message()))
                .toList();
        return new MasterStockResult(master.getId(), master.getName(), notice, pushed, skipped, failures.size(),
                failures);
    }
}
