package com.pms.service;

import com.pms.domain.Seller;
import com.pms.domain.SellerShippingPayer;
import com.pms.dto.request.ShippingPayerRequest;
import com.pms.dto.response.ShippingPayerView;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.SellerRepository;
import com.pms.repository.SellerShippingPayerRepository;
import com.pms.service.shipping.ShippingPayerHistory;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * {@link SellerShippingPayerService} implementation (FEATURE_2612_10 R13 · R18 · D37).
 *
 * <p>Every save and delete runs the D37 check ({@link #rejectIndirectPayer}) on the history as it would be after
 * the change — a chain (B pays for A while B has its own payer, or A has a payer while paying for another seller)
 * or a mutual pair is refused with 400.
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class SellerShippingPayerServiceImpl implements SellerShippingPayerService {

    private static final String PAYER_HAS_PAYER_MESSAGE = "%s은(는) %s에 배송비를 대신 내 주는 판매자가 지정되어 있어 대신 내 주는 판매자로 고를 수 없습니다";
    private static final String PAYS_FOR_OTHERS_MESSAGE = "%s은(는) %s에 %s의 배송비를 대신 내 주고 있어 대신 내 주는 판매자를 지정할 수 없습니다";

    private final SellerShippingPayerRepository sellerShippingPayerRepository;
    private final SellerRepository sellerRepository;

    @Override
    public List<ShippingPayerView> list(Long sellerId) {
        findSeller(sellerId);
        return sellerShippingPayerRepository.findBySellerIdNewestFirst(sellerId).stream()
                .map(SellerShippingPayerServiceImpl::toView)
                .toList();
    }

    @Override
    @Transactional
    public List<ShippingPayerView> save(Long sellerId, ShippingPayerRequest request) {
        Seller seller = findSeller(sellerId);
        Long payerSellerId = request.payerSellerId();
        if (Objects.equals(payerSellerId, sellerId)) {
            throw new IllegalArgumentException("자기 자신을 대신 내 주는 판매자로 지정할 수 없습니다");
        }
        Seller payer = payerSellerId == null ? null : findSeller(payerSellerId);
        LocalDate start = YearMonth.parse(request.startMonth()).atDay(1);

        SellerShippingPayer row = sellerShippingPayerRepository.findBySeller_IdAndStartMonth(sellerId, start)
                .map(existing -> existing.toBuilder().payerSeller(payer).build())
                .orElseGet(() -> SellerShippingPayer.builder()
                        .seller(seller)
                        .startMonth(start)
                        .payerSeller(payer)
                        .build());

        List<SellerShippingPayer> after = new ArrayList<>(sellerShippingPayerRepository.findAllWithSellers().stream()
                .filter(other -> row.getId() == null || !Objects.equals(other.getId(), row.getId()))
                .toList());
        after.add(row);
        rejectIndirectPayer(seller, after);

        sellerShippingPayerRepository.save(row);
        return list(sellerId);
    }

    @Override
    @Transactional
    public List<ShippingPayerView> delete(Long sellerId, Long payerId) {
        SellerShippingPayer row = sellerShippingPayerRepository.findById(payerId)
                .filter(found -> Objects.equals(found.getSeller().getId(), sellerId))
                .orElseThrow(() -> new ResourceNotFoundException("SellerShippingPayer", payerId));

        List<SellerShippingPayer> after = sellerShippingPayerRepository.findAllWithSellers().stream()
                .filter(other -> !Objects.equals(other.getId(), payerId))
                .toList();
        rejectIndirectPayer(row.getSeller(), after);

        sellerShippingPayerRepository.delete(row);
        return list(sellerId);
    }

    /**
     * PLAN R18 · D37 — the only place of the overlap check. For every start month of the history after the change:
     * ① the seller's payer has its own payer that month, or ② the seller has a payer and pays for another seller
     * that month → 400. ① wins when both hold.
     */
    private void rejectIndirectPayer(Seller seller, List<SellerShippingPayer> after) {
        ShippingPayerHistory history = ShippingPayerHistory.of(after);
        for (YearMonth month : history.startMonths()) {
            Seller payer = history.payerOf(seller, month);
            if (payer != null && history.payerOf(payer, month) != null) {
                throw new IllegalArgumentException(String.format(PAYER_HAS_PAYER_MESSAGE, payer.getSellerName(), month));
            }
            if (payer != null) {
                List<Seller> payees = history.payeesOf(seller, month);
                if (!payees.isEmpty()) {
                    throw new IllegalArgumentException(String.format(PAYS_FOR_OTHERS_MESSAGE,
                            seller.getSellerName(), month, payees.get(0).getSellerName()));
                }
            }
        }
    }

    private Seller findSeller(Long sellerId) {
        return sellerRepository.findById(sellerId)
                .orElseThrow(() -> new ResourceNotFoundException("Seller", sellerId));
    }

    private static ShippingPayerView toView(SellerShippingPayer row) {
        Seller payer = row.getPayerSeller();
        return new ShippingPayerView(
                row.getId(),
                YearMonth.from(row.getStartMonth()).toString(),
                payer == null ? null : payer.getId(),
                payer == null ? null : payer.getSellerName());
    }
}
