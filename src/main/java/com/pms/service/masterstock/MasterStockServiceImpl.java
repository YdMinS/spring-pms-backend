package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductComponent;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterSaleStatus;
import com.pms.domain.MasterStockMode;
import com.pms.domain.MasterStockState;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.Product;
import com.pms.domain.SalePause;
import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.ChannelPauseLine;
import com.pms.dto.response.MasterStockResult;
import com.pms.dto.response.RelatedMasterLine;
import com.pms.dto.response.ReleasePreviewResponse;
import com.pms.dto.response.SellerStockLine;
import com.pms.dto.response.SoldOutPreviewResponse;
import com.pms.dto.response.StockWarningLine;
import com.pms.exception.MasterSaleStatusChangedException;
import com.pms.exception.MasterSaleStoppedException;
import com.pms.exception.MasterStockStateChangedException;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import com.pms.service.listing.ChannelStockPushService;
import com.pms.service.listing.StockPushLine;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Master stock endpoints (FEATURE_2612_03 / E1 · E2 · E6 · R3 · R7 · R15 · R17, FEATURE_2612_13 / E1P · E2P · E7 · E14 · D62 ~ D68).
 *
 * <p>Common flow: validate (no writes) → {@code transactionTemplate.execute}(lock → a release re-reads the sold-out state with a scalar query (never the persistence context) and checks it, 409 when it moved (FEATURE_2612_04 / D20 · R6); the sale status is read the same way (FEATURE_2612_17 / D12 · D16) → save → targets) → after the commit
 * {@link ChannelStockPushService#push} per master (only when something moved) → {@link MasterStockResult}. Shortage
 * records are neither read nor written here (D50); the stock ledger is not read.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MasterStockServiceImpl implements MasterStockService {

    static final String CHANNEL_PAUSE_NOT_ACTUAL = "실제 재고 마스터만 판매채널을 일시 정지할 수 있습니다";

    private final MasterProductRepository masterProductRepository;
    private final MasterProductComponentRepository componentRepository;
    private final MasterProductOptionRepository optionRepository;
    private final ProductListingRepository productListingRepository;
    private final ProductListingOptionRepository productListingOptionRepository;
    private final MasterStockRecalculator masterStockRecalculator;
    private final SalePauseWriter salePauseWriter;
    private final ProductStockReader productStockReader;
    private final MasterStockStateReader masterStockStateReader;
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
            requireNotStopped(byId.stream().map(MasterProduct::getId).toList());
            Map<Long, Map<Long, List<Long>>> moved = new LinkedHashMap<>();
            for (MasterProduct master : byId) {
                Long id = master.getId();
                if (master.getStockMode() == MasterStockMode.ACTUAL) {
                    // FEATURE_2612_13 / D62 · D63: a pause only — the master and product numbers stay.
                    salePauseWriter.pauseMaster(id);
                    masterStockRecalculator.writeStockState(id);
                } else {
                    // R15 · R3: every option 0, every channel option of every listing (switched-off and channel-only too).
                    writeOptions(id, option -> true, 0);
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
    public SoldOutPreviewResponse soldOutPreview(List<Long> masterIds) {
        List<MasterProduct> masters = requireScopedMasters(masterIds);
        Set<Long> requested = masters.stream().map(MasterProduct::getId).collect(Collectors.toSet());
        Map<Long, Product> actualProducts = new TreeMap<>();
        componentRepository.findWithProductByMasterProductIdIn(requested).stream()
                .map(MasterProductComponent::getProduct)
                .filter(product -> product != null && product.isActualStock())
                .forEach(product -> actualProducts.putIfAbsent(product.getId(), product));
        if (actualProducts.isEmpty()) {
            return new SoldOutPreviewResponse(List.of(), List.of());
        }

        // D48: the numbers still above 0, product id ascending (per seller = one line per seller).
        Map<Long, Integer> integrated = productStockReader.integratedStocks(actualProducts.keySet());
        Map<Long, List<SellerStockLine>> bySeller = productStockReader.sellerStocks(actualProducts.keySet());
        List<StockWarningLine> warnings = new ArrayList<>();
        for (Product product : actualProducts.values()) {
            if (product.isStockPerSeller()) {
                bySeller.getOrDefault(product.getId(), List.of()).stream()
                        .filter(line -> line.unitStock() > 0)
                        .forEach(line -> warnings.add(new StockWarningLine(product.getId(), product.getProductName(),
                                line.sellerName(), line.unitStock())));
            } else {
                Integer number = integrated.get(product.getId());
                if (number != null && number > 0) {
                    warnings.add(new StockWarningLine(product.getId(), product.getProductName(), null, number));
                }
            }
        }

        // D74 · D23: the other masters using those products, master id ascending.
        List<Long> relatedIds = componentRepository.findMasterIdsContainingAny(actualProducts.keySet()).stream()
                .filter(id -> !requested.contains(id))
                .distinct()
                .sorted()
                .toList();
        List<RelatedMasterLine> related = new ArrayList<>();
        if (!relatedIds.isEmpty()) {
            Map<Long, MasterProduct> relatedMasters = masterProductRepository.findScopedByIdIn(relatedIds).stream()
                    .collect(Collectors.toMap(MasterProduct::getId, master -> master, (a, b) -> a));
            Map<Long, Set<Long>> sharedByMaster = new HashMap<>();
            componentRepository.findWithProductByMasterProductIdIn(relatedIds).stream()
                    .filter(component -> actualProducts.containsKey(component.getProduct().getId()))
                    .forEach(component -> sharedByMaster
                            .computeIfAbsent(component.getMasterProduct().getId(), id -> new TreeSet<>())
                            .add(component.getProduct().getId()));
            Map<Long, MasterStockState> states = masterStockStateReader.states(relatedIds);
            for (Long id : relatedIds) {
                MasterProduct master = relatedMasters.get(id);
                if (master == null) {
                    continue;
                }
                List<String> names = sharedByMaster.getOrDefault(id, Set.of()).stream()
                        .map(productId -> actualProducts.get(productId).getProductName())
                        .toList();
                MasterStockState state = states.get(id);
                related.add(new RelatedMasterLine(id, master.getName(),
                        master.getStockMode() == null ? null : master.getStockMode().name(), names,
                        state == null ? null : state.name()));
            }
        }
        return new SoldOutPreviewResponse(warnings, related);
    }

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public MasterStockBatchResponse release(List<Long> masterIds, boolean reviveChannelPauses) {
        return releaseMasters(masterIds, reviveChannelPauses, false);
    }

    /**
     * E2 and the sale resume share this one release (FEATURE_2612_17 / R7). {@code resume} = the masters must be stopped
     * (sold out or not, D5) and go back to SELLING first; otherwise they must be sold out.
     */
    private MasterStockBatchResponse releaseMasters(List<Long> masterIds, boolean reviveChannelPauses, boolean resume) {
        List<MasterProduct> masters = requireScopedMasters(masterIds);
        Map<Long, Map<Long, Map<Long, Integer>>> before = snapshots(masters);
        Map<Long, Map<Long, List<Long>>> targets = transactionTemplate.execute(status -> {
            masters.stream()
                    .sorted((a, b) -> a.getId().compareTo(b.getId()))
                    .forEach(master -> masterStockRecalculator.lockComponents(master.getId()));
            List<Long> ids = masters.stream().map(MasterProduct::getId).toList();
            if (resume) {
                if (masterProductRepository.findIdsBySaleStatus(ids, MasterSaleStatus.STOPPED).size() != ids.size()) {
                    throw new MasterSaleStatusChangedException();
                }
            } else {
                requireMasterSoldOut(ids);
            }
            Map<Long, Map<Long, List<Long>>> moved = new LinkedHashMap<>();
            for (MasterProduct master : masters) {
                Long id = master.getId();
                if (resume) {
                    masterProductRepository.updateSaleStatus(id, MasterSaleStatus.SELLING.name());
                }
                if (master.getStockMode() == MasterStockMode.ACTUAL) {
                    // FEATURE_2612_13 / D67: the master pause goes; the channel pause only when revived.
                    salePauseWriter.clearMaster(id, reviveChannelPauses
                            ? EnumSet.allOf(SalePause.class)
                            : EnumSet.of(SalePause.MASTER_SOLD_OUT));
                    masterStockRecalculator.writeOptionStocks(id);
                } else {
                    writeOptions(id, option -> true, null);
                    writeChannelOptions(allChannelOptions(id), option -> true, null);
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
    public ReleasePreviewResponse releasePreview(List<Long> masterIds) {
        List<MasterProduct> masters = requireScopedMasters(masterIds).stream()
                .sorted(Comparator.comparing(MasterProduct::getId))
                .toList();
        Map<Long, List<ProductListing>> cellsByMaster = productListingRepository
                .findWithSellerByMasterProductIdIn(masters.stream().map(MasterProduct::getId).toList()).stream()
                .filter(cell -> cell.getMasterProduct() != null)
                .collect(Collectors.groupingBy(cell -> cell.getMasterProduct().getId()));
        List<ChannelPauseLine> lines = new ArrayList<>();
        for (MasterProduct master : masters) {
            List<ProductListing> cells = cellsByMaster.getOrDefault(master.getId(), List.of()).stream()
                    .sorted(Comparator.comparing(ProductListing::getId))
                    .toList();
            for (ProductListing cell : cells) {
                boolean channelPaused = productListingOptionRepository.findByProductListingId(cell.getId()).stream()
                        .anyMatch(option -> option.getSalePause() == SalePause.CHANNEL);
                if (channelPaused) {
                    lines.add(new ChannelPauseLine(master.getId(), master.getName(), cell.getId(),
                            cell.getSeller() == null ? null : cell.getSeller().getSellerName(),
                            cell.getPlatform() == null ? null : cell.getPlatform().name()));
                }
            }
        }
        return new ReleasePreviewResponse(lines);
    }

    // ---------------------------------------------------------------- sale stop · resume (FEATURE_2612_17)

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public MasterStockBatchResponse stopSale(List<Long> masterIds) {
        List<MasterProduct> masters = requireScopedMasters(masterIds);
        List<Long> ids = masters.stream().map(MasterProduct::getId).toList();
        Map<Long, Map<Long, Map<Long, Integer>>> before = snapshots(masters);
        Map<Long, Map<Long, List<Long>>> targets = transactionTemplate.execute(status -> {
            ids.stream().sorted().forEach(masterStockRecalculator::lockComponents);
            if (!masterProductRepository.findIdsBySaleStatus(ids, MasterSaleStatus.STOPPED).isEmpty()) {
                throw new MasterSaleStatusChangedException();
            }
            Map<Long, Map<Long, List<Long>>> moved = new LinkedHashMap<>();
            for (Long id : ids) {
                // D8 · D10: the numbers and pauses stay — a stopped master resolves to 0 for every channel option.
                masterProductRepository.updateSaleStatus(id, MasterSaleStatus.STOPPED.name());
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
    public MasterStockBatchResponse resumeSale(List<Long> masterIds, boolean reviveChannelPauses) {
        return releaseMasters(masterIds, reviveChannelPauses, true);
    }

    // ---------------------------------------------------------------- E6 · E7

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public MasterStockResult releaseChannel(Long masterId, Long listingId) {
        MasterProduct master = requireScopedMaster(masterId);
        ProductListing listing = requireMasterListing(masterId, listingId);
        Map<Long, Map<Long, Integer>> before = masterStockRecalculator.snapshot(masterId);
        if (master.getStockMode() == MasterStockMode.ACTUAL) {
            Map<Long, List<Long>> targets = transactionTemplate.execute(status -> {
                masterStockRecalculator.lockComponents(masterId);
                requireNotStopped(List.of(masterId));
                boolean paused = productListingOptionRepository.findByProductListingId(listing.getId()).stream()
                        .anyMatch(option -> option.getSalePause() != null);
                if (!paused) {
                    throw new MasterStockStateChangedException();
                }
                // FEATURE_2612_13 / D68: every pause of this channel, whatever the reason; the other channels stay.
                salePauseWriter.clearListing(listing.getId());
                masterStockRecalculator.writeOptionStocks(masterId);
                return masterStockRecalculator.changedSince(before, masterId);
            });
            return MasterStockResult.of(master, null, push(targets));
        }
        boolean soldOut = masterStockRecalculator.isSoldOut(masterId);
        Map<Long, List<Long>> targets = transactionTemplate.execute(status -> {
            masterStockRecalculator.lockComponents(masterId);
            requireNotStopped(List.of(masterId));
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
                writeOptions(masterId, option -> true, null);
            }
            writeChannelOptions(productListingOptionRepository.findByProductListingId(listing.getId()),
                    option -> true, null);
            return masterStockRecalculator.changedSince(before, masterId);
        });
        return MasterStockResult.of(master, null, push(targets));
    }

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public MasterStockResult pauseChannel(Long masterId, Long listingId) {
        MasterProduct master = requireScopedMaster(masterId);
        if (master.getStockMode() != MasterStockMode.ACTUAL) {
            throw new IllegalArgumentException(CHANNEL_PAUSE_NOT_ACTUAL);
        }
        ProductListing listing = requireMasterListing(masterId, listingId);
        Map<Long, Map<Long, Integer>> before = masterStockRecalculator.snapshot(masterId);
        Map<Long, List<Long>> targets = transactionTemplate.execute(status -> {
            masterStockRecalculator.lockComponents(masterId);
            requireNotStopped(List.of(masterId));
            // FEATURE_2612_13 / D68: every active option of the channel gets CHANNEL.
            salePauseWriter.pauseListing(listing.getId());
            masterStockRecalculator.writeStockState(masterId);
            return masterStockRecalculator.changedSince(before, masterId);
        });
        return MasterStockResult.of(master, null, push(targets));
    }

    // ---------------------------------------------------------------- E14

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public MasterStockBatchResponse clearSalePauses(List<Long> listingOptionIds) {
        List<Long> ids = new ArrayList<>(new LinkedHashSet<>(listingOptionIds));
        Map<Long, ProductListingOption> found = productListingOptionRepository.findWithConfigByIdIn(ids).stream()
                .collect(Collectors.toMap(ProductListingOption::getId, option -> option, (a, b) -> a));
        Set<Long> masterIdSet = new TreeSet<>();
        for (Long id : ids) {
            ProductListingOption option = found.get(id);
            if (option == null || option.getProductListing() == null) {
                throw new ResourceNotFoundException("ProductListingOption", id);
            }
            if (option.getProductListing().getMasterProduct() != null) {
                masterIdSet.add(option.getProductListing().getMasterProduct().getId());
            }
        }
        List<MasterProduct> masters = masterIdSet.isEmpty()
                ? List.of()
                : masterProductRepository.findScopedByIdIn(masterIdSet).stream()
                        .sorted(Comparator.comparing(MasterProduct::getId))
                        .toList();
        Map<Long, Map<Long, Map<Long, Integer>>> before = snapshots(masters);
        Map<Long, Map<Long, List<Long>>> targets = transactionTemplate.execute(status -> {
            masters.forEach(master -> masterStockRecalculator.lockComponents(master.getId()));
            requireNotStopped(new ArrayList<>(masterIdSet));
            salePauseWriter.clearOptions(ids);
            Map<Long, Map<Long, List<Long>>> moved = new LinkedHashMap<>();
            for (MasterProduct master : masters) {
                Long id = master.getId();
                if (master.getStockMode() == MasterStockMode.ACTUAL) {
                    masterStockRecalculator.writeOptionStocks(id);
                } else {
                    masterStockRecalculator.writeStockState(id);
                }
                moved.put(id, masterStockRecalculator.changedSince(before.get(id), id));
            }
            return moved;
        });
        return new MasterStockBatchResponse(masters.stream()
                .map(master -> MasterStockResult.of(master, null, push(targets.get(master.getId()))))
                .toList());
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

    /**
     * FEATURE_2612_17 / D12 · R3: none of the masters may be stopped (scalar read after the lock) — else nothing is saved.
     */
    private void requireNotStopped(Collection<Long> masterIds) {
        if (masterIds.isEmpty()) {
            return;
        }
        if (!masterProductRepository.findIdsBySaleStatus(masterIds, MasterSaleStatus.STOPPED).isEmpty()) {
            throw new MasterSaleStoppedException();
        }
    }

    /**
     * D20 · R6: every master must still be SOLD_OUT (computed state, read after the lock — FEATURE_2612_16 / D18) —
     * else nothing is saved.
     */
    private void requireMasterSoldOut(Collection<Long> ids) {
        Map<Long, MasterStockState> states = masterStockStateReader.states(ids);
        if (ids.stream().anyMatch(id -> states.get(id) != MasterStockState.SOLD_OUT)) {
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

    /** The listing must be this master's (else 404). */
    private ProductListing requireMasterListing(Long masterId, Long listingId) {
        return productListingRepository.findScopedById(listingId)
                .filter(found -> found.getMasterProduct() != null && masterId.equals(found.getMasterProduct().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("ProductListing", listingId));
    }

    private Map<Long, Map<Long, Map<Long, Integer>>> snapshots(List<MasterProduct> masters) {
        Map<Long, Map<Long, Map<Long, Integer>>> before = new HashMap<>();
        masters.forEach(master -> before.put(master.getId(), masterStockRecalculator.snapshot(master.getId())));
        return before;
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
