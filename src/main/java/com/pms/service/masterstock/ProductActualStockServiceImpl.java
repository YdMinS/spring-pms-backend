package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductComponent;
import com.pms.domain.MasterSaleStatus;
import com.pms.domain.MasterStockMode;
import com.pms.domain.MasterStockState;
import com.pms.domain.Product;
import com.pms.domain.SalePause;
import com.pms.domain.Seller;
import com.pms.domain.StockMovementType;
import com.pms.domain.StockReason;
import com.pms.dto.request.ActualStockCount;
import com.pms.dto.request.ActualStockMethodRequest;
import com.pms.dto.request.ActualStockOffRequest;
import com.pms.dto.request.ActualStockOnRequest;
import com.pms.dto.request.StockMovementRequest;
import com.pms.dto.response.ActualStockMasterLine;
import com.pms.dto.response.ActualStockOffPreviewResponse;
import com.pms.dto.response.ActualStockOnPreviewResponse;
import com.pms.dto.response.ActualStockProductLine;
import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.MasterStockResult;
import com.pms.dto.response.ProductActualStockResponse;
import com.pms.dto.response.SellerBalanceLine;
import com.pms.dto.response.StockBalanceView;
import com.pms.exception.MasterSaleStatusChangedException;
import com.pms.exception.MasterStockStateChangedException;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.MasterProductComponentRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.MasterUnitShortageRepository;
import com.pms.repository.ProductRepository;
import com.pms.repository.ProductUnitStockRepository;
import com.pms.repository.SellerRepository;
import com.pms.service.PurchaseSettingService;
import com.pms.service.listing.ChannelStockPushService;
import com.pms.service.listing.StockPushLine;
import com.pms.service.stock.StockLedgerService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Switch on · switch off · counting method · read of a product's actual stock (FEATURE_2612_13 / E8 ~ E13 · R9 · R10).
 *
 * <p>Writes follow {@code MasterStockServiceImpl}: validate (no writes) → {@code transactionTemplate.execute}(master
 * component locks in master id order → save). Switch on and method change leave the numbers and the market push to
 * {@link ProductStockSync#recompute} (R9 — no push of their own); switch off pushes the moved channel options after
 * the commit. The ledger is written only by the switch-on count difference (D45).</p>
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ProductActualStockServiceImpl implements ProductActualStockService {

    static final String ALREADY_ACTUAL = "이미 실제 재고로 관리 중인 물품입니다";
    static final String NOT_ACTUAL_PRODUCT = "실제 재고로 관리 중인 물품이 아닙니다";
    static final String SAME_METHOD = "이미 그 방식입니다";
    static final String NOTICE_PUSH_AFTER_SAVE = "저장했습니다 — 마켓 재고는 이어서 보냅니다(결과는 판매채널 재고 창에서 확인)";
    static final String COUNT_NOT_IN_REQUEST = "켜는 물품의 실사 숫자만 넣을 수 있습니다";
    static final String RELEASE_STATE_INVALID = "releaseMasterState 는 SOLD_OUT · STOPPED 만 받습니다";

    private final ProductRepository productRepository;
    private final MasterProductRepository masterProductRepository;
    private final MasterProductComponentRepository componentRepository;
    private final ProductUnitStockRepository productUnitStockRepository;
    private final MasterUnitShortageRepository masterUnitShortageRepository;
    private final SellerRepository sellerRepository;
    private final PurchaseSettingService purchaseSettingService;
    private final StockLedgerService stockLedgerService;
    private final ProductStockSync productStockSync;
    private final SalePauseWriter salePauseWriter;
    private final MasterStockRecalculator masterStockRecalculator;
    private final ProductStockReader productStockReader;
    private final MasterStockStateReader masterStockStateReader;
    private final ChannelStockPushService channelStockPushService;
    private final TransactionTemplate transactionTemplate;

    // ---------------------------------------------------------------- E8 · E9

    @Override
    public ActualStockOnPreviewResponse onPreview(List<Long> productIds) {
        List<Product> products = requireProducts(productIds);
        List<Long> ids = products.stream().map(Product::getId).toList();
        List<ActualStockProductLine> productLines = products.stream()
                .map(product -> new ActualStockProductLine(product.getId(), product.getProductName(),
                        product.isActualStock(), product.isStockPerSeller()))
                .toList();
        boolean stockLinked = purchaseSettingService.isStockLinked();
        List<SellerBalanceLine> sellers = new ArrayList<>();
        if (!stockLinked) {
            List<Seller> all = sellerRepository.findAll(Sort.by("id"));
            List<Product> byId = products.stream().sorted(Comparator.comparing(Product::getId)).toList();
            for (Product product : byId) {
                for (Seller seller : all) {
                    sellers.add(new SellerBalanceLine(seller.getId(), seller.getSellerName(), product.getId(),
                            balanceOf(product.getId(), seller.getId())));
                }
            }
        }
        return new ActualStockOnPreviewResponse(stockLinked, productLines, masterLines(ids, false), sellers);
    }

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public MasterStockBatchResponse turnOn(ActualStockOnRequest request) {
        List<Product> products = requireProducts(request.getProductIds());
        if (products.stream().anyMatch(Product::isActualStock)) {
            throw new IllegalArgumentException(ALREADY_ACTUAL);
        }
        List<Long> productIds = products.stream().map(Product::getId).toList();
        List<ActualStockCount> counts = request.getCounts() == null ? List.of() : request.getCounts();
        if (counts.stream().anyMatch(count -> !productIds.contains(count.getProductId()))) {
            throw new IllegalArgumentException(COUNT_NOT_IN_REQUEST);
        }
        boolean perSeller = Boolean.TRUE.equals(request.getPerSeller());
        boolean stockLinked = purchaseSettingService.isStockLinked();
        List<MasterProduct> masters = mastersUsing(productIds);
        Map<Long, MasterStockMode> modeBefore = new HashMap<>();
        masters.forEach(master -> modeBefore.put(master.getId(), master.getStockMode()));

        transactionTemplate.execute(status -> {
            masters.forEach(master -> masterStockRecalculator.lockComponents(master.getId()));
            LocalDateTime now = LocalDateTime.now();
            for (Product product : products) {
                productRepository.save(product.toBuilder()
                        .actualStock(true)
                        .stockPerSeller(perSeller)
                        .actualStockSince(now)
                        .build());
            }
            productRepository.flush();
            for (MasterProduct master : masters) {
                MasterStockMode mode = masterStockRecalculator.refreshStockMode(master.getId());
                if (modeBefore.get(master.getId()) == MasterStockMode.ALWAYS_STOCKED && mode == MasterStockMode.ACTUAL) {
                    // D69 ②: the zeros become pauses before the numbers are computed.
                    salePauseWriter.zerosToPauses(master.getId());
                }
            }
            if (!stockLinked) {
                // D45 · D80 ③: one ADJUST row per changed count — counted minus the current balance.
                for (ActualStockCount count : counts) {
                    long difference = count.getQuantity() - balanceOf(count.getProductId(), count.getSellerId());
                    if (difference != 0) {
                        stockLedgerService.record(new StockMovementRequest(count.getProductId(), count.getSellerId(),
                                StockMovementType.ADJUST, (int) difference, StockReason.COUNT_DIFF, null, null, null,
                                null, LocalDate.now()));
                    }
                }
            }
            // R9: the one push is the recompute's own.
            productStockSync.recompute(productIds, true);
            return null;
        });
        return noticeResults(masters);
    }

    // ---------------------------------------------------------------- E10 · E11

    @Override
    public ActualStockOffPreviewResponse offPreview(List<Long> productIds) {
        List<Product> products = requireProducts(productIds);
        requireActual(products);
        return new ActualStockOffPreviewResponse(masterLines(products.stream().map(Product::getId).toList(), true));
    }

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public MasterStockBatchResponse turnOff(ActualStockOffRequest request) {
        MasterStockState expected = request.expectedReleaseState();
        if (expected != MasterStockState.SOLD_OUT && expected != MasterStockState.STOPPED) {
            throw new IllegalArgumentException(RELEASE_STATE_INVALID);
        }
        List<Product> products = requireProducts(request.getProductIds());
        requireActual(products);
        List<Long> productIds = products.stream().map(Product::getId).toList();
        Long releaseMasterId = request.getReleaseMasterId();
        boolean revive = request.revive();
        List<MasterProduct> masters = mastersUsing(productIds);
        Map<Long, Map<Long, Map<Long, Integer>>> before = new HashMap<>();
        masters.forEach(master -> before.put(master.getId(), masterStockRecalculator.snapshot(master.getId())));

        Map<Long, Map<Long, List<Long>>> targets = transactionTemplate.execute(status -> {
            masters.forEach(master -> masterStockRecalculator.lockComponents(master.getId()));
            if (releaseMasterId != null) {
                // FEATURE_2612_16 / D18: the computed state, read after the lock and before the first write.
                if (masterStockStateReader.states(List.of(releaseMasterId)).get(releaseMasterId) != expected) {
                    if (expected == MasterStockState.STOPPED) {
                        throw new MasterSaleStatusChangedException();
                    }
                    throw new MasterStockStateChangedException();
                }
                // FEATURE_2612_17 / D19: only the released master is resumed; the other stopped masters stay stopped.
                if (expected == MasterStockState.STOPPED
                        && masters.stream().anyMatch(master -> master.getId().equals(releaseMasterId))) {
                    masterProductRepository.updateSaleStatus(releaseMasterId, MasterSaleStatus.SELLING.name());
                }
            }
            for (Product product : products) {
                productRepository.save(product.toBuilder()
                        .actualStock(false)
                        .stockPerSeller(false)
                        .actualStockSince(null)
                        .build());
                productUnitStockRepository.deleteByProductId(product.getId());
            }
            // R10: the shortage records of the products go with the numbers.
            masterUnitShortageRepository.deleteAll(masterUnitShortageRepository.findByProductIdIn(productIds));
            productRepository.flush();
            Map<Long, Map<Long, List<Long>>> moved = new LinkedHashMap<>();
            for (MasterProduct master : masters) {
                Long id = master.getId();
                MasterStockMode mode = masterStockRecalculator.refreshStockMode(id);
                if (mode == MasterStockMode.ACTUAL) {
                    masterStockRecalculator.writeOptionStocks(id);
                } else if (id.equals(releaseMasterId)) {
                    // D69: the master that pressed D51 ② is sold empty; its CHANNEL pauses follow D67.
                    masterStockRecalculator.clearOptionStocks(id);
                    if (revive) {
                        salePauseWriter.clearMaster(id, EnumSet.allOf(SalePause.class));
                    } else {
                        salePauseWriter.clearMaster(id, EnumSet.of(SalePause.MASTER_SOLD_OUT));
                        salePauseWriter.channelPausesToZeros(id);
                    }
                } else {
                    // D69 ①: the pauses become zeros.
                    masterStockRecalculator.clearOptionStocks(id);
                    salePauseWriter.pausesToZeros(id);
                }
                moved.put(id, masterStockRecalculator.changedSince(before.get(id), id));
            }
            return moved;
        });
        return new MasterStockBatchResponse(masters.stream()
                .map(master -> MasterStockResult.of(master, null, push(targets.get(master.getId()))))
                .toList());
    }

    // ---------------------------------------------------------------- E12 · E13

    @Override
    public ProductActualStockResponse get(Long productId) {
        Product product = requireProduct(productId);
        List<Long> ids = List.of(product.getId());
        return new ProductActualStockResponse(product.getId(), product.getProductName(), product.isActualStock(),
                product.isStockPerSeller(), product.getActualStockSince(),
                productStockReader.integratedStocks(ids).get(product.getId()),
                productStockReader.sellerStocks(ids).getOrDefault(product.getId(), List.of()),
                masterLines(ids, product.isActualStock()));
    }

    @Override
    @Transactional(propagation = Propagation.SUPPORTS)
    public MasterStockBatchResponse changeMethod(Long productId, ActualStockMethodRequest request) {
        Product product = requireProduct(productId);
        if (!product.isActualStock()) {
            throw new IllegalArgumentException(NOT_ACTUAL_PRODUCT);
        }
        boolean perSeller = Boolean.TRUE.equals(request.getPerSeller());
        if (product.isStockPerSeller() == perSeller) {
            throw new IllegalArgumentException(SAME_METHOD);
        }
        List<MasterProduct> masters = mastersUsing(List.of(product.getId()));
        transactionTemplate.execute(status -> {
            masters.forEach(master -> masterStockRecalculator.lockComponents(master.getId()));
            productRepository.save(product.toBuilder().stockPerSeller(perSeller).build());
            productUnitStockRepository.deleteByProductId(product.getId());
            productRepository.flush();
            // D26 · R9: no number input — the recompute writes the new rows and pushes.
            productStockSync.recompute(List.of(product.getId()), true);
            return null;
        });
        return noticeResults(masters);
    }

    // ---------------------------------------------------------------- merge (R13 · D76)

    @Override
    @Transactional
    public MergeStockPlan beforeMerge(Long sourceId, Long targetId) {
        Product source = productRepository.findById(sourceId)
                .orElseThrow(() -> new ResourceNotFoundException("Product", sourceId));
        Product target = productRepository.findById(targetId)
                .orElseThrow(() -> new ResourceNotFoundException("Product", targetId));
        if (!source.isActualStock() && !target.isActualStock()) {
            return MergeStockPlan.NONE;
        }
        // R1: the master component locks come before any product number lock.
        List<MasterProduct> masters = mastersUsing(List.of(sourceId, targetId));
        List<Long> masterIds = masters.stream().map(MasterProduct::getId).toList();
        Map<Long, MasterStockMode> modesBefore = new HashMap<>();
        for (MasterProduct master : masters) {
            masterStockRecalculator.lockComponents(master.getId());
            modesBefore.put(master.getId(), master.getStockMode());
        }
        if (!target.isActualStock()) {
            // D76: an off target takes the source's method and switch-on time; an on target keeps its own.
            productRepository.save(target.toBuilder()
                    .actualStock(true)
                    .stockPerSeller(source.isStockPerSeller())
                    .actualStockSince(source.getActualStockSince())
                    .build());
            productRepository.flush();
        }
        return new MergeStockPlan(true, masterIds, modesBefore);
    }

    @Override
    @Transactional
    public void afterMerge(MergeStockPlan plan, Long sourceId, Long targetId, Collection<Long> deletedMasterIds) {
        if (!plan.actual()) {
            return;
        }
        productUnitStockRepository.deleteByProductId(sourceId);
        for (Long masterId : plan.masterIds()) {
            if (deletedMasterIds.contains(masterId)) {
                continue;
            }
            MasterStockMode mode = masterStockRecalculator.refreshStockMode(masterId);
            if (mode == MasterStockMode.ACTUAL && plan.modesBefore().get(masterId) == MasterStockMode.ALWAYS_STOCKED) {
                // D76 → D69 ②: the zeros become pauses before the numbers are computed.
                salePauseWriter.zerosToPauses(masterId);
            }
        }
        // R9: the one push is the recompute's — the target is on, so every surviving master of the plan is covered.
        productStockSync.recompute(List.of(targetId), true);
    }

    // ---------------------------------------------------------------- deploy-time switch (R14)

    @Override
    @Transactional
    public int migrateCurrentTenant() {
        List<Long> actualMasterIds = masterProductRepository.findByStockMode(MasterStockMode.ACTUAL).stream()
                .map(MasterProduct::getId)
                .toList();
        if (actualMasterIds.isEmpty()) {
            return 0;
        }
        Map<Long, Product> offProducts = new HashMap<>();
        for (MasterProductComponent component : componentRepository.findWithProductByMasterProductIdIn(actualMasterIds)) {
            Product product = component.getProduct();
            if (product != null && !product.isActualStock()) {
                offProducts.putIfAbsent(product.getId(), product);
            }
        }
        if (offProducts.isEmpty()) {
            return 0;
        }
        List<Product> products = offProducts.values().stream()
                .sorted(Comparator.comparing(Product::getId))
                .toList();
        List<Long> productIds = products.stream().map(Product::getId).toList();
        // R1: the master component locks first, master id ascending.
        List<Long> masterIds = componentRepository.findMasterIdsContainingAny(productIds).stream()
                .sorted()
                .toList();
        masterIds.forEach(masterStockRecalculator::lockComponents);
        LocalDateTime now = LocalDateTime.now();
        for (Product product : products) {
            productRepository.save(product.toBuilder()
                    .actualStock(true)
                    .stockPerSeller(false)
                    .actualStockSince(now)
                    .build());
        }
        productRepository.flush();
        for (Long masterId : masterIds) {
            if (masterStockRecalculator.refreshStockMode(masterId) == MasterStockMode.ACTUAL) {
                // D69 ②: masters already ACTUAL before the switch included.
                salePauseWriter.zerosToPauses(masterId);
            }
        }
        // R9: the one push is the recompute's. D71: no ledger row, the stock link is not read.
        productStockSync.recompute(productIds, false);
        return products.size();
    }

    // ---------------------------------------------------------------- helpers

    /** Request order, repeats removed; the first id not found (absent or another tenant's) is a 404. */
    private List<Product> requireProducts(List<Long> productIds) {
        List<Product> products = new ArrayList<>();
        for (Long id : new LinkedHashSet<>(productIds)) {
            products.add(requireProduct(id));
        }
        return products;
    }

    private Product requireProduct(Long id) {
        return productRepository.findScopedById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product", id));
    }

    private static void requireActual(List<Product> products) {
        if (products.stream().anyMatch(product -> !product.isActualStock())) {
            throw new IllegalArgumentException(NOT_ACTUAL_PRODUCT);
        }
    }

    /** The masters using any of the products, master id ascending (tenant-scoped read). */
    private List<MasterProduct> mastersUsing(Collection<Long> productIds) {
        List<Long> masterIds = componentRepository.findMasterIdsContainingAny(productIds);
        if (masterIds.isEmpty()) {
            return List.of();
        }
        return masterProductRepository.findScopedByIdIn(masterIds).stream()
                .sorted(Comparator.comparing(MasterProduct::getId))
                .toList();
    }

    /**
     * The masters using the products. {@code judgeBecomes}: true = a master with no actual-stock component outside
     * {@code productIds} becomes ALWAYS_STOCKED (D31); false = always false.
     */
    private List<ActualStockMasterLine> masterLines(Collection<Long> productIds, boolean judgeBecomes) {
        List<MasterProduct> masters = mastersUsing(productIds);
        if (masters.isEmpty()) {
            return List.of();
        }
        Map<Long, List<MasterProductComponent>> componentsByMaster = judgeBecomes
                ? componentRepository.findWithProductByMasterProductIdIn(
                        masters.stream().map(MasterProduct::getId).toList()).stream()
                        .collect(Collectors.groupingBy(component -> component.getMasterProduct().getId()))
                : Map.of();
        Map<Long, MasterStockState> states = masterStockStateReader.states(
                masters.stream().map(MasterProduct::getId).toList());
        Set<Long> leaving = Set.copyOf(productIds);
        return masters.stream()
                .map(master -> {
                    boolean becomes = judgeBecomes && componentsByMaster.getOrDefault(master.getId(), List.of())
                            .stream()
                            .map(MasterProductComponent::getProduct)
                            .noneMatch(product -> product != null && product.isActualStock()
                                    && !leaving.contains(product.getId()));
                    MasterStockState state = states.get(master.getId());
                    return new ActualStockMasterLine(master.getId(), master.getName(),
                            master.getStockMode() == null ? null : master.getStockMode().name(),
                            state == null ? null : state.name(), becomes);
                })
                .toList();
    }

    /** R9: the push is the recompute's, so every master reports the T19 notice and no push line. */
    private static MasterStockBatchResponse noticeResults(List<MasterProduct> masters) {
        return new MasterStockBatchResponse(masters.stream()
                .map(master -> MasterStockResult.of(master, NOTICE_PUSH_AFTER_SAVE, List.of()))
                .toList());
    }

    /**
     * The one balance: the sum of {@code onHand} of the seller's rows (2612_03 D31 — the undecided row's D131 share
     * counts for its seller); none = 0.
     */
    private long balanceOf(Long productId, Long sellerId) {
        return stockLedgerService.balances(productId, sellerId, null).stream()
                .mapToLong(StockBalanceView::onHand)
                .sum();
    }

    /** Sends one master's moved channel options after the commit; nothing moved = no call. */
    private List<StockPushLine> push(Map<Long, List<Long>> targets) {
        if (targets == null || targets.isEmpty()) {
            return List.of();
        }
        return channelStockPushService.push(targets);
    }
}
