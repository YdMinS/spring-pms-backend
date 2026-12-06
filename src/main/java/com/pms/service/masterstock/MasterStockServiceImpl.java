package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductComponent;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterStockMode;
import com.pms.domain.MasterStockState;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.dto.request.MasterChannelReleaseRequest;
import com.pms.dto.request.MasterStockModeRequest;
import com.pms.dto.request.MasterUnitInput;
import com.pms.dto.request.MasterUnitStockRequest;
import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.MasterStockResult;
import com.pms.dto.response.MasterUnitStockLine;
import com.pms.dto.response.MasterUnitStockResponse;
import com.pms.dto.response.StockBalanceView;
import com.pms.exception.MasterStockStateChangedException;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import com.pms.service.PurchaseSettingService;
import com.pms.service.listing.ChannelStockPushService;
import com.pms.service.listing.StockPushLine;
import com.pms.service.stock.StockLedgerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Master stock endpoints (FEATURE_2612_03 / E1~E6 · PLAN §3-5 · R3~R8 · R15 · R17).
 *
 * <p>Common flow: validate (no writes) → {@code transactionTemplate.execute}(lock → a release re-reads the sold-out state with a scalar query (never the persistence context) and checks it, 409 when it moved (FEATURE_2612_04 / D20 · R6) → save → targets) → after the commit
 * {@link ChannelStockPushService#push} per master (only when something moved) → {@link MasterStockResult}. Shortage
 * records are neither read nor written here (D50); the stock ledger is read only (R16).</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MasterStockServiceImpl implements MasterStockService {

    private static final String NOT_ACTUAL = "실제 재고 모드 마스터만 낱개 재고를 넣을 수 있습니다";
    private static final String UNITS_MISMATCH = "구성상품마다 낱개 재고를 넣어야 합니다";
    private static final String SAME_MODE = "이미 그 재고 관리 방식입니다";

    private final MasterProductRepository masterProductRepository;
    private final MasterProductComponentRepository componentRepository;
    private final MasterProductOptionRepository optionRepository;
    private final ProductListingRepository productListingRepository;
    private final ProductListingOptionRepository productListingOptionRepository;
    private final StockLedgerService stockLedgerService;
    private final PurchaseSettingService purchaseSettingService;
    private final MasterStockRecalculator masterStockRecalculator;
    private final ChannelStockPushService channelStockPushService;
    private final TransactionTemplate transactionTemplate;

    // ---------------------------------------------------------------- E1 · E2

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public MasterStockBatchResponse soldOut(List<Long> masterIds) {
        List<MasterProduct> masters = requireScopedMasters(masterIds);
        Map<Long, Map<Long, Map<Long, Integer>>> before = snapshots(masters);
        Map<Long, Map<Long, List<Long>>> targets = transactionTemplate.execute(status -> {
            List<MasterProduct> byId = masters.stream()
                    .sorted((a, b) -> a.getId().compareTo(b.getId())).toList();
            byId.forEach(master -> masterStockRecalculator.lockComponents(master.getId()));
            Map<Long, Map<Long, List<Long>>> moved = new LinkedHashMap<>();
            for (MasterProduct master : byId) {
                Long id = master.getId();
                writeOptions(id, option -> true, 0);
                if (master.getStockMode() == MasterStockMode.ACTUAL) {
                    // R4: the channels follow the master's 0 — they are not written (D44).
                    zeroUnits(id);
                } else {
                    // R3: every channel option of every listing, switched-off and channel-only included.
                    writeChannelOptions(allChannelOptions(id), option -> true, 0);
                }
                moved.put(id, masterStockRecalculator.changedSince(before.get(id), id));
            }
            return moved;
        });
        return new MasterStockBatchResponse(masters.stream()
                .map(master -> MasterStockResult.of(master, null, push(targets.get(master.getId()))))
                .toList());
    }

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public MasterStockBatchResponse release(List<Long> masterIds) {
        List<MasterProduct> masters = requireScopedMasters(masterIds);
        Map<Long, Map<Long, Map<Long, Integer>>> before = snapshots(masters);
        Map<Long, Map<Long, List<Long>>> targets = transactionTemplate.execute(status -> {
            masters.stream()
                    .sorted((a, b) -> a.getId().compareTo(b.getId()))
                    .forEach(master -> masterStockRecalculator.lockComponents(master.getId()));
            requireMasterSoldOut(masters.stream().map(MasterProduct::getId).toList());
            Map<Long, Map<Long, List<Long>>> moved = new LinkedHashMap<>();
            for (MasterProduct master : masters) {
                Long id = master.getId();
                writeOptions(id, option -> true, null);
                writeChannelOptions(allChannelOptions(id), option -> true, null);
                if (master.getStockMode() == MasterStockMode.ACTUAL) {
                    // D4: an ACTUAL master is released to 9999 too — it becomes ALWAYS_STOCKED (units kept, D11).
                    masterProductRepository.save(master.toBuilder().stockMode(MasterStockMode.ALWAYS_STOCKED).build());
                }
                moved.put(id, masterStockRecalculator.changedSince(before.get(id), id));
            }
            return moved;
        });
        return new MasterStockBatchResponse(masters.stream()
                .map(master -> MasterStockResult.of(master, null, push(targets.get(master.getId()))))
                .toList());
    }

    // ---------------------------------------------------------------- E3

    @Override
    public MasterUnitStockResponse getUnitStocks(Long masterId) {
        MasterProduct master = requireScopedMaster(masterId);
        boolean stockLinked = purchaseSettingService.isStockLinked();
        List<MasterUnitStockLine> lines = componentRepository.findWithProductByMasterProductIdIn(List.of(masterId))
                .stream()
                .map(component -> new MasterUnitStockLine(
                        component.getProduct().getId(),
                        component.getProduct().getProductName(),
                        component.getUnitStock(),
                        stockLinked ? balanceOf(component.getProduct().getId()) : null))
                .toList();
        return new MasterUnitStockResponse(master.getId(), master.getStockMode(), stockLinked, lines);
    }

    /** D31: every seller's positive balance, the unassigned seller and negatives left out. */
    private Long balanceOf(Long productId) {
        return stockLedgerService.balances(productId, null, null).stream()
                .filter(view -> view.sellerId() != null && view.onHand() > 0)
                .mapToLong(StockBalanceView::onHand)
                .sum();
    }

    // ---------------------------------------------------------------- E4

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public MasterStockResult saveUnitStocks(Long masterId, MasterUnitStockRequest request) {
        MasterProduct master = requireScopedMaster(masterId);
        if (!request.isRelease() && master.getStockMode() != MasterStockMode.ACTUAL) {
            throw new IllegalArgumentException(NOT_ACTUAL);
        }
        Map<Long, Integer> units = requireUnits(masterId, request.getUnits());
        Map<Long, Map<Long, Integer>> before = masterStockRecalculator.snapshot(masterId);
        Map<Long, List<Long>> targets = transactionTemplate.execute(status -> {
            masterStockRecalculator.lockComponents(masterId);
            if (request.isRelease()) {
                requireMasterSoldOut(List.of(masterId));
                if (master.getStockMode() != MasterStockMode.ACTUAL) {
                    // D14: a release with unit stock turns an ALWAYS_STOCKED master into ACTUAL (before the recompute).
                    masterProductRepository.save(master.toBuilder().stockMode(MasterStockMode.ACTUAL).build());
                }
            }
            writeUnits(masterId, units);
            if (request.isRelease()) {
                // R6: a master-level release clears every channel zero.
                writeChannelOptions(allChannelOptions(masterId), option -> isZero(option.getStockQuantity()), null);
            }
            masterStockRecalculator.writeOptionStocks(masterId);
            return masterStockRecalculator.changedSince(before, masterId);
        });
        return MasterStockResult.of(master, null, push(targets));
    }

    // ---------------------------------------------------------------- E5

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public MasterStockResult changeStockMode(Long masterId, MasterStockModeRequest request) {
        MasterProduct master = requireScopedMaster(masterId);
        MasterStockMode target = request.getStockMode();
        if (master.getStockMode() == target) {
            throw new IllegalArgumentException(SAME_MODE);
        }
        boolean soldOut = masterStockRecalculator.isSoldOut(masterId);
        Map<Long, Integer> units = target == MasterStockMode.ACTUAL && !soldOut
                ? requireUnits(masterId, request.getUnits())
                : null;
        Map<Long, Map<Long, Integer>> before = masterStockRecalculator.snapshot(masterId);
        Map<Long, List<Long>> targets = transactionTemplate.execute(status -> {
            masterStockRecalculator.lockComponents(masterId);
            if (target == MasterStockMode.ACTUAL) {
                List<ProductListingOption> channelOptions = allChannelOptions(masterId);
                if (soldOut) {
                    // R8: units 0 (the request is ignored), channel zeros cleared everywhere, linked numbers cleared.
                    zeroUnits(masterId);
                    writeChannelOptions(channelOptions, option -> isZero(option.getStockQuantity())
                            || (isLinked(option) && option.getStockQuantity() != null), null);
                } else {
                    writeUnits(masterId, units);
                    // D45: a linked channel option keeps only empty or 0.
                    writeChannelOptions(channelOptions, option -> isLinked(option)
                            && option.getStockQuantity() != null && !isZero(option.getStockQuantity()), null);
                }
                masterProductRepository.save(master.toBuilder().stockMode(MasterStockMode.ACTUAL).build());
                if (!soldOut) {
                    masterStockRecalculator.writeOptionStocks(masterId);
                }
            } else {
                if (soldOut) {
                    // D44: the empty channels keep the master's sold-out as their own 0.
                    writeChannelOptions(allChannelOptions(masterId), option -> option.getStockQuantity() == null, 0);
                } else {
                    writeOptions(masterId, option -> true, null);
                }
                masterProductRepository.save(master.toBuilder().stockMode(MasterStockMode.ALWAYS_STOCKED).build());
            }
            return masterStockRecalculator.changedSince(before, masterId);
        });
        return MasterStockResult.of(master, null, push(targets));
    }

    // ---------------------------------------------------------------- E6

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public MasterStockResult releaseChannel(Long masterId, Long listingId, MasterChannelReleaseRequest request) {
        MasterProduct master = requireScopedMaster(masterId);
        ProductListing listing = productListingRepository.findScopedById(listingId)
                .filter(found -> found.getMasterProduct() != null && masterId.equals(found.getMasterProduct().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("ProductListing", listingId));
        boolean soldOut = masterStockRecalculator.isSoldOut(masterId);
        boolean actual = master.getStockMode() == MasterStockMode.ACTUAL;
        Map<Long, Integer> units = actual && soldOut
                ? requireUnits(masterId, request == null ? null : request.getUnits())
                : null;
        Map<Long, Map<Long, Integer>> before = masterStockRecalculator.snapshot(masterId);
        Map<Long, List<Long>> targets = transactionTemplate.execute(status -> {
            masterStockRecalculator.lockComponents(masterId);
            requireChannelSoldOut(masterId, listing.getId(), soldOut);
            if (soldOut) {
                // R7: the other listings stay sold out — their empty linked options get their own 0 first.
                List<ProductListingOption> others = new ArrayList<>();
                for (ProductListing cell : productListingRepository.findByMasterProductId(masterId)) {
                    if (!cell.getId().equals(listing.getId())) {
                        others.addAll(productListingOptionRepository.findByProductListingId(cell.getId()));
                    }
                }
                writeChannelOptions(others, option -> isLinked(option) && option.getStockQuantity() == null, 0);
                if (!actual) {
                    writeOptions(masterId, option -> true, null);
                }
            }
            writeChannelOptions(productListingOptionRepository.findByProductListingId(listing.getId()),
                    option -> true, null);
            if (actual && soldOut) {
                writeUnits(masterId, units);
                masterStockRecalculator.writeOptionStocks(masterId);
            }
            return masterStockRecalculator.changedSince(before, masterId);
        });
        return MasterStockResult.of(master, null, push(targets));
    }

    // ---------------------------------------------------------------- helpers

    /** R15: request order, repeats removed; the first id not found (absent or another tenant's) is a 404. */
    private List<MasterProduct> requireScopedMasters(List<Long> masterIds) {
        List<Long> ids = new ArrayList<>(new LinkedHashSet<>(masterIds));
        Map<Long, MasterProduct> found = masterProductRepository.findScopedByIdIn(ids).stream()
                .collect(Collectors.toMap(MasterProduct::getId, master -> master, (a, b) -> a));
        List<MasterProduct> masters = new ArrayList<>();
        for (Long id : ids) {
            MasterProduct master = found.get(id);
            if (master == null) {
                throw new ResourceNotFoundException("MasterProduct", id);
            }
            masters.add(master);
        }
        return masters;
    }

    /** D20 · R6: every master must still be SOLD_OUT in the DB (scalar read after the lock) — else nothing is saved. */
    private void requireMasterSoldOut(Collection<Long> ids) {
        List<Object[]> rows = masterProductRepository.findStockStatesByIdIn(ids);
        if (rows.size() < ids.size() || rows.stream().anyMatch(row -> row[1] != MasterStockState.SOLD_OUT)) {
            throw new MasterStockStateChangedException();
        }
    }

    /**
     * D20 · D23 · PLAN §3-7: the master's sold-out state must match the one that picked the save branch, and the
     * channel must still be releasable (master sold out, or at least one active option and every one at 0).
     */
    private void requireChannelSoldOut(Long masterId, Long listingId, boolean soldOutBefore) {
        boolean masterSoldOutNow = masterProductRepository.findStockStatesByIdIn(List.of(masterId)).stream()
                .anyMatch(row -> row[1] == MasterStockState.SOLD_OUT);
        if (masterSoldOutNow != soldOutBefore) {
            throw new MasterStockStateChangedException();
        }
        List<Integer> activeStocks = productListingOptionRepository.findActiveStocksByListingId(listingId);
        boolean channelSoldOut = !activeStocks.isEmpty() && activeStocks.stream().allMatch(MasterStockServiceImpl::isZero);
        if (!masterSoldOutNow && !channelSoldOut) {
            throw new MasterStockStateChangedException();
        }
    }

    private MasterProduct requireScopedMaster(Long id) {
        return masterProductRepository.findScopedById(id)
                .orElseThrow(() -> new ResourceNotFoundException("MasterProduct", id));
    }

    private Map<Long, Map<Long, Map<Long, Integer>>> snapshots(List<MasterProduct> masters) {
        Map<Long, Map<Long, Map<Long, Integer>>> before = new HashMap<>();
        masters.forEach(master -> before.put(master.getId(), masterStockRecalculator.snapshot(master.getId())));
        return before;
    }

    /**
     * Units must name every component product once — no more, no less (else {@code UNITS_MISMATCH}).
     *
     * @return product id → unit stock
     */
    private Map<Long, Integer> requireUnits(Long masterId, List<MasterUnitInput> units) {
        if (units == null || units.isEmpty()) {
            throw new IllegalArgumentException(UNITS_MISMATCH);
        }
        Map<Long, Integer> byProduct = new LinkedHashMap<>();
        for (MasterUnitInput unit : units) {
            if (unit.getProductId() == null || byProduct.put(unit.getProductId(), unit.getUnitStock()) != null
                    || unit.getUnitStock() == null) {
                throw new IllegalArgumentException(UNITS_MISMATCH);
            }
        }
        Set<Long> componentIds = componentRepository.findByMasterProductId(masterId).stream()
                .map(component -> component.getProduct().getId())
                .collect(Collectors.toCollection(HashSet::new));
        if (!componentIds.equals(byProduct.keySet())) {
            throw new IllegalArgumentException(UNITS_MISMATCH);
        }
        return byProduct;
    }

    /** Every channel option of every listing of the master — switched-off ones included. */
    private List<ProductListingOption> allChannelOptions(Long masterId) {
        List<ProductListingOption> options = new ArrayList<>();
        for (ProductListing cell : productListingRepository.findByMasterProductId(masterId)) {
            options.addAll(productListingOptionRepository.findByProductListingId(cell.getId()));
        }
        return options;
    }

    /** Sets the master options picked by {@code which} to {@code value} (only the ones that differ are saved). */
    private void writeOptions(Long masterId, Predicate<MasterProductOption> which, Integer value) {
        int saved = 0;
        for (MasterProductOption option : optionRepository.findByMasterProductId(masterId)) {
            if (which.test(option) && !Objects.equals(option.getStockQuantity(), value)) {
                optionRepository.save(option.toBuilder().stockQuantity(value).build());
                saved++;
            }
        }
        if (saved > 0) {
            masterStockRecalculator.writeStockState(masterId);
        }
    }

    /** Sets the channel options picked by {@code which} to {@code value} (one saveAll of the ones that differ). */
    private void writeChannelOptions(List<ProductListingOption> options, Predicate<ProductListingOption> which,
                                     Integer value) {
        List<ProductListingOption> changed = options.stream()
                .filter(which)
                .filter(option -> !Objects.equals(option.getStockQuantity(), value))
                .map(option -> option.toBuilder().stockQuantity(value).build())
                .toList();
        if (!changed.isEmpty()) {
            productListingOptionRepository.saveAll(changed);
        }
    }

    /** Writes the requested unit stock into the component rows (only the ones that differ are saved). */
    private void writeUnits(Long masterId, Map<Long, Integer> units) {
        for (MasterProductComponent component : componentRepository.findByMasterProductId(masterId)) {
            Integer value = units.get(component.getProduct().getId());
            if (!Objects.equals(component.getUnitStock(), value)) {
                componentRepository.save(component.toBuilder().unitStock(value).build());
            }
        }
    }

    /** D38: every component unit stock 0. */
    private void zeroUnits(Long masterId) {
        for (MasterProductComponent component : componentRepository.findByMasterProductId(masterId)) {
            if (!isZero(component.getUnitStock())) {
                componentRepository.save(component.toBuilder().unitStock(0).build());
            }
        }
    }

    /** Sends one master's moved channel options after the commit; nothing moved = no call. */
    private List<StockPushLine> push(Map<Long, List<Long>> targets) {
        if (targets == null || targets.isEmpty()) {
            return List.of();
        }
        return channelStockPushService.push(targets);
    }

    private static boolean isLinked(ProductListingOption option) {
        return option.getMasterProductOption() != null;
    }

    private static boolean isZero(Integer value) {
        return Integer.valueOf(0).equals(value);
    }
}
