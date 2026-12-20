package com.pms.service.masterstock;

import com.pms.domain.MasterProduct;
import com.pms.domain.MasterProductOption;
import com.pms.domain.MasterSaleStatus;
import com.pms.domain.ProductListing;
import com.pms.domain.ProductListingOption;
import com.pms.domain.SalePause;
import com.pms.dto.response.PausedOptionView;
import com.pms.repository.MasterProductOptionRepository;
import com.pms.repository.MasterProductRepository;
import com.pms.repository.ProductListingOptionRepository;
import com.pms.repository.ProductListingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * The one writer of the channel option 「판매 일시 정지」 column (FEATURE_2612_13 / D62 · D63 · D64 · D68 · D69 · D81).
 *
 * <p>「The master's channel options」 = every option of every channel of the master; 「linked」 = an option with a master
 * option. Only the options whose value changes are saved ({@code saveAll}). The stock numbers are written by
 * {@link MasterStockRecalculator}; this class writes numbers only for the turn-off moves of D69 ①.</p>
 *
 * <p>No {@code @Transactional}: every method joins the caller's transaction.</p>
 *
 * <pre>
 * salePauseWriter.pauseMaster(masterId);                         // sold out: MASTER_SOLD_OUT on the open options
 * if (salePauseWriter.fullyPaused(masterId)) { ... }             // D64
 * salePauseWriter.clearMaster(masterId, EnumSet.of(SalePause.MASTER_SOLD_OUT));
 * </pre>
 *
 * <p>❌ Do not write {@code salePause} anywhere else. ❌ Do not use {@code ProductListingOption.active} as a pause.</p>
 */
@Component
@RequiredArgsConstructor
public class SalePauseWriter {

    private final MasterProductRepository masterProductRepository;
    private final MasterProductOptionRepository optionRepository;
    private final ProductListingRepository productListingRepository;
    private final ProductListingOptionRepository productListingOptionRepository;
    private final MasterStockRecalculator masterStockRecalculator;

    /** D63: every linked active option that is not paused gets {@code MASTER_SOLD_OUT}. */
    public int pauseMaster(Long masterId) {
        return write(optionsOf(masterId),
                option -> linked(option) && active(option) && option.getSalePause() == null,
                option -> option.toBuilder().salePause(SalePause.MASTER_SOLD_OUT).build());
    }

    /** D68: every active option of the channel gets {@code CHANNEL}. */
    public int pauseListing(Long listingId) {
        return write(productListingOptionRepository.findByProductListingId(listingId),
                option -> active(option) && option.getSalePause() != SalePause.CHANNEL,
                option -> option.toBuilder().salePause(SalePause.CHANNEL).build());
    }

    /** Clears the pauses whose reason is in {@code reasons}, over the master's channel options. */
    public int clearMaster(Long masterId, Set<SalePause> reasons) {
        return write(optionsOf(masterId),
                option -> option.getSalePause() != null && reasons.contains(option.getSalePause()),
                option -> option.toBuilder().salePause(null).build());
    }

    /** D68: clears every pause of the channel, whatever the reason. */
    public int clearListing(Long listingId) {
        return write(productListingOptionRepository.findByProductListingId(listingId),
                option -> option.getSalePause() != null,
                option -> option.toBuilder().salePause(null).build());
    }

    /** Clears the pause of these options. */
    public int clearOptions(Collection<Long> listingOptionIds) {
        return write(productListingOptionRepository.findAllById(listingOptionIds),
                option -> option.getSalePause() != null,
                option -> option.toBuilder().salePause(null).build());
    }

    /** D64: at least one linked active option, and every linked active option is paused. */
    public boolean fullyPaused(Long masterId) {
        List<ProductListingOption> open = optionsOf(masterId).stream()
                .filter(option -> linked(option) && active(option))
                .toList();
        return !open.isEmpty() && open.stream().allMatch(option -> option.getSalePause() != null);
    }

    /**
     * D69 ②: every master option 0 → every linked active option {@code MASTER_SOLD_OUT}; otherwise only the linked
     * active options whose stock is 0 get {@code CHANNEL}. No number is written.
     */
    public void zerosToPauses(Long masterId) {
        List<MasterProductOption> masterOptions = optionRepository.findByMasterProductId(masterId);
        boolean allZero = !masterOptions.isEmpty()
                && masterOptions.stream().allMatch(option -> Objects.equals(option.getStockQuantity(), 0));
        if (allZero) {
            write(optionsOf(masterId),
                    option -> linked(option) && active(option) && option.getSalePause() != SalePause.MASTER_SOLD_OUT,
                    option -> option.toBuilder().salePause(SalePause.MASTER_SOLD_OUT).build());
        } else {
            write(optionsOf(masterId),
                    option -> linked(option) && active(option) && Objects.equals(option.getStockQuantity(), 0)
                            && option.getSalePause() != SalePause.CHANNEL,
                    option -> option.toBuilder().salePause(SalePause.CHANNEL).build());
        }
    }

    /**
     * D69 ①: fully paused → every master option and every channel option of the master 0 (switched-off and
     * channel-only options too); otherwise only the paused options 0. Then every pause is cleared and the sold-out
     * state rewritten.
     */
    public void pausesToZeros(Long masterId) {
        boolean full = fullyPaused(masterId);
        if (full) {
            List<MasterProductOption> masterChanged = optionRepository.findByMasterProductId(masterId).stream()
                    .filter(option -> !Objects.equals(option.getStockQuantity(), 0))
                    .map(option -> option.toBuilder().stockQuantity(0).build())
                    .toList();
            if (!masterChanged.isEmpty()) {
                optionRepository.saveAll(masterChanged);
            }
        }
        write(optionsOf(masterId),
                option -> option.getSalePause() != null || (full && !Objects.equals(option.getStockQuantity(), 0)),
                option -> option.toBuilder()
                        .stockQuantity(full || option.getSalePause() != null ? Integer.valueOf(0) : option.getStockQuantity())
                        .salePause(null)
                        .build());
        masterStockRecalculator.writeStockState(masterId);
    }

    /**
     * D69 (the master that pressed D51 ②), 「그대로 두기」: only the {@code CHANNEL} options get 0 and lose the pause; the
     * master option numbers stay as they are.
     */
    public void channelPausesToZeros(Long masterId) {
        write(optionsOf(masterId),
                option -> option.getSalePause() == SalePause.CHANNEL,
                option -> option.toBuilder().stockQuantity(0).salePause(null).build());
        masterStockRecalculator.writeStockState(masterId);
    }

    /**
     * D66: the active, paused options of these masters — master id, channel id, option id ascending. A stopped master's
     * options are left out (FEATURE_2612_17 / D20).
     */
    public List<PausedOptionView> pausedOptions(Collection<Long> masterIds) {
        List<PausedOptionView> views = new ArrayList<>();
        List<Long> sorted = masterIds.stream().distinct().sorted().toList();
        if (sorted.isEmpty()) {
            return views;
        }
        Set<Long> stopped = new HashSet<>(
                masterProductRepository.findIdsBySaleStatus(sorted, MasterSaleStatus.STOPPED));
        List<Long> ids = sorted.stream().filter(id -> !stopped.contains(id)).toList();
        if (ids.isEmpty()) {
            return views;
        }
        // One query for the masters, one for the cells with their sellers (seller is LAZY).
        Map<Long, MasterProduct> masters = masterProductRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(MasterProduct::getId, Function.identity()));
        Map<Long, List<ProductListing>> cellsByMaster = productListingRepository.findWithSellerByMasterProductIdIn(ids)
                .stream()
                .filter(cell -> cell.getMasterProduct() != null)
                .collect(Collectors.groupingBy(cell -> cell.getMasterProduct().getId()));
        for (Long masterId : ids) {
            MasterProduct master = masters.get(masterId);
            if (master == null) {
                continue;
            }
            List<ProductListing> cells = cellsByMaster.getOrDefault(masterId, List.of()).stream()
                    .sorted(Comparator.comparing(ProductListing::getId))
                    .toList();
            for (ProductListing cell : cells) {
                productListingOptionRepository.findByProductListingId(cell.getId()).stream()
                        .filter(option -> active(option) && option.getSalePause() != null)
                        .sorted(Comparator.comparing(ProductListingOption::getId))
                        .forEach(option -> views.add(new PausedOptionView(option.getId(), masterId, master.getName(),
                                cell.getId(),
                                cell.getSeller() == null ? null : cell.getSeller().getSellerName(),
                                cell.getPlatform() == null ? null : cell.getPlatform().name(),
                                option.getOptionName(), option.getSalePause().name())));
            }
        }
        return views;
    }

    /**
     * D81 · D82: the new options that are not paused get {@code MASTER_SOLD_OUT}, switched off or not. The sold-out
     * state is written by the {@code writeOptionStocks} that follows ({@code NewChannelOptionStock.after}).
     */
    public int pauseNewOptions(Collection<Long> listingOptionIds) {
        return write(productListingOptionRepository.findAllById(listingOptionIds),
                option -> option.getSalePause() == null,
                option -> option.toBuilder().salePause(SalePause.MASTER_SOLD_OUT).build());
    }

    /** Every option of every channel of the master. */
    private List<ProductListingOption> optionsOf(Long masterId) {
        List<ProductListingOption> options = new ArrayList<>();
        for (ProductListing cell : productListingRepository.findByMasterProductId(masterId)) {
            options.addAll(productListingOptionRepository.findByProductListingId(cell.getId()));
        }
        return options;
    }

    private int write(List<ProductListingOption> options, Predicate<ProductListingOption> changes,
                      Function<ProductListingOption, ProductListingOption> change) {
        List<ProductListingOption> changed = options.stream().filter(changes).map(change).toList();
        if (!changed.isEmpty()) {
            productListingOptionRepository.saveAll(changed);
        }
        return changed.size();
    }

    private static boolean linked(ProductListingOption option) {
        return option.getMasterProductOption() != null;
    }

    private static boolean active(ProductListingOption option) {
        return Boolean.TRUE.equals(option.getActive());
    }
}
