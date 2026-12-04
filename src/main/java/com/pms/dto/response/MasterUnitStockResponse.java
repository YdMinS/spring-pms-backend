package com.pms.dto.response;

import com.pms.domain.MasterStockMode;

import java.util.List;

/**
 * Unit stock of a master's components (FEATURE_2612_03 / E3 · R14).
 *
 * @param stockLinked the tenant's stock link is on (the balances are filled only then)
 */
public record MasterUnitStockResponse(Long masterId, MasterStockMode stockMode, boolean stockLinked,
                                      List<MasterUnitStockLine> components) {
}
