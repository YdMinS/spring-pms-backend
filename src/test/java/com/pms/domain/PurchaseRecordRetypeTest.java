package com.pms.domain;

import com.pms.dto.request.PurchaseRecordRequest;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 「매입가 넣기」 rules of {@link PurchaseRecord} (FEATURE_2611_16 D2 · D3 · D6 · D13 · D18) — the retyped amount, the
 * receipt kind, the receipt line and the latest-mover check shared with the debt screen.
 */
class PurchaseRecordRetypeTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 7);
    private final Product product = Product.builder().id(1L).productName("양말").price(new BigDecimal("900")).build();
    private final Seller seller = Seller.builder().id(2L).sellerName("A상사").build();

    private PurchaseRecord record(long id, LocalDate day, int quantity) {
        return PurchaseRecord.builder().id(id).product(product).seller(seller).purchasedOn(day).quantity(quantity)
                .unitPrice(new BigDecimal("900.0000")).totalAmount(new BigDecimal("2700.00"))
                .reflectToBasePrice(false).stockLinked(true)
                .priceFilledAt(LocalDateTime.of(2026, 11, 1, 9, 0)).build();
    }

    /** D6: total → unit = total / quantity (4 places); unit → total = unit × quantity (2 places); the debt mark stays. */
    @Test
    void withRetypedAmount_totalOrUnit() {
        PurchaseRecord byTotal = record(10L, DAY, 3).withRetypedAmount(new BigDecimal("1000"), null, true);
        assertThat(byTotal.getUnitPrice()).isEqualTo(new BigDecimal("333.3333"));
        assertThat(byTotal.getTotalAmount()).isEqualTo(new BigDecimal("1000.00"));
        assertThat(byTotal.getReflectToBasePrice()).isTrue();
        assertThat(byTotal.getPriceFilledAt()).isEqualTo(LocalDateTime.of(2026, 11, 1, 9, 0));

        PurchaseRecord byUnit = record(10L, DAY, 3).withRetypedAmount(null, new BigDecimal("1234.5"), false);
        assertThat(byUnit.getUnitPrice()).isEqualTo(new BigDecimal("1234.5000"));
        assertThat(byUnit.getTotalAmount()).isEqualTo(new BigDecimal("3703.50"));
        assertThat(byUnit.getQuantity()).isEqualTo(3);

        assertThatThrownBy(() -> record(10L, DAY, 3).withRetypedAmount(BigDecimal.ONE, BigDecimal.ONE, true))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("총액과 단가 중 하나만 입력하세요");
    }

    /** D13 · D18: no receipt · a receipt without its photo · a receipt with its photo. */
    @Test
    void receiptKind_byReceiptAndPhoto() {
        PurchaseReceipt later = PurchaseReceipt.builder().id(5L).build();
        PurchaseReceipt photo = PurchaseReceipt.builder().id(6L).photoUrl("https://bucket/r.png").build();
        assertThat(record(10L, DAY, 1).receiptKind()).isEqualTo(PurchaseRecord.ReceiptKind.NO_RECEIPT);
        assertThat(record(10L, DAY, 1).toBuilder().receipt(later).build().receiptKind())
                .isEqualTo(PurchaseRecord.ReceiptKind.RECEIPT_LATER);
        assertThat(record(10L, DAY, 1).toBuilder().receipt(photo).build().receiptKind())
                .isEqualTo(PurchaseRecord.ReceiptKind.RECEIPT);
    }

    /** D2: a found-stock purchase bound to a receipt loses the mark. */
    @Test
    void asReceiptLine_clearsFoundStock() {
        PurchaseReceipt receipt = PurchaseReceipt.builder().id(6L).photoUrl("https://bucket/r.png").build();
        PurchaseRecord line = record(10L, DAY, 1).asFoundStock(LocalDateTime.of(2026, 11, 7, 10, 0))
                .asReceiptLine(receipt);
        assertThat(line.getReceipt()).isSameAs(receipt);
        assertThat(line.getFoundStockAt()).isNull();
    }

    /** D3 (FEATURE_2610_19 D144 ①): a later purchase day, or the same day and a later record, is newer. */
    @Test
    void isLatestMover_byDayThenRecordOrder() {
        PurchaseRecord target = record(10L, DAY, 1);
        assertThat(PurchaseRecord.isLatestMover(target, List.of(target, record(9L, DAY, 1)))).isTrue();
        assertThat(PurchaseRecord.isLatestMover(target, List.of(record(11L, DAY, 1)))).isFalse();
        assertThat(PurchaseRecord.isLatestMover(target, List.of(record(4L, DAY.plusDays(1), 1)))).isFalse();
        assertThat(PurchaseRecord.isLatestMover(target, List.of(record(20L, DAY.minusDays(1), 1)))).isTrue();
    }

    /** FEATURE_2612_06 D9 · R10: a count-only correction keeps the amount — 19 × 1,000 over 4 = 4,750. */
    @Test
    void keptAmountUnit_keepsAmount() {
        assertThat(PurchaseRecord.keptAmountUnit(new BigDecimal("1000.0000"), 19, 4))
                .isEqualTo(new BigDecimal("4750.0000"));
    }

    /** FEATURE_2612_06 D17 · R10: a combined count of 0 keeps the unit price. */
    @Test
    void keptAmountUnit_zeroCountKeepsUnit() {
        assertThat(PurchaseRecord.keptAmountUnit(new BigDecimal("1000.0000"), 19, 0))
                .isEqualTo(new BigDecimal("1000.0000"));
    }

    /** FEATURE_2612_09 D18 · D19: a typed total → TOTAL · a typed unit or the registered price → UNIT · none → null. */
    @Test
    void of_amountBasisByTypedSide() {
        Product noPrice = Product.builder().id(3L).productName("장갑").build();
        PurchaseRecord byTotal = PurchaseRecord.of(product, seller,
                new PurchaseRecordRequest(1L, 2L, DAY, 3, new BigDecimal("2700"), null, null, null));
        PurchaseRecord byUnit = PurchaseRecord.of(product, seller,
                new PurchaseRecordRequest(1L, 2L, DAY, 3, null, new BigDecimal("900"), null, null));
        PurchaseRecord byRegistered = PurchaseRecord.of(product, seller,
                new PurchaseRecordRequest(1L, 2L, DAY, 3, null, null, null, null));
        PurchaseRecord none = PurchaseRecord.of(noPrice, seller,
                new PurchaseRecordRequest(3L, 2L, DAY, 3, null, null, null, null));

        assertThat(byTotal.getAmountBasis()).isEqualTo(AmountBasis.TOTAL);
        assertThat(byUnit.getAmountBasis()).isEqualTo(AmountBasis.UNIT);
        assertThat(byRegistered.getAmountBasis()).isEqualTo(AmountBasis.UNIT);
        assertThat(none.getAmountBasis()).isNull();
    }

    /** FEATURE_2612_09 D18 · D20: a unit price typed on the debt screen or filled from the registered price → UNIT. */
    @Test
    void withTypedUnitPriceAndBasePriceFill_markUnit() {
        LocalDateTime at = LocalDateTime.of(2026, 11, 7, 9, 0);
        PurchaseRecord typed = record(10L, DAY, 3).withAmountBasis(AmountBasis.TOTAL)
                .withTypedUnitPrice(new BigDecimal("1000"), false, at);
        PurchaseRecord filled = record(10L, DAY, 3).withAmountBasis(AmountBasis.TOTAL)
                .withBasePriceFill(new BigDecimal("900"), at);

        assertThat(typed.getAmountBasis()).isEqualTo(AmountBasis.UNIT);
        assertThat(filled.getAmountBasis()).isEqualTo(AmountBasis.UNIT);
    }

    /** FEATURE_2612_09 D20: a retyped amount keeps the side — the caller marks a person's side. */
    @Test
    void withRetypedAmount_keepsAmountBasis() {
        PurchaseRecord kept = record(10L, DAY, 3).withAmountBasis(AmountBasis.TOTAL)
                .withRetypedAmount(null, new BigDecimal("1234.5"), false);
        PurchaseRecord none = record(10L, DAY, 3).withRetypedAmount(new BigDecimal("1000"), null, true);

        assertThat(kept.getAmountBasis()).isEqualTo(AmountBasis.TOTAL);
        assertThat(kept.getUnitPrice()).isEqualTo(new BigDecimal("1234.5000"));
        assertThat(none.getAmountBasis()).isNull();
        assertThat(none.getUnitPrice()).isEqualTo(new BigDecimal("333.3333"));
    }

    /** FEATURE_2612_09 D20: a correction record carries no side — it is judged by the original. */
    @Test
    void correctionOf_carriesNoAmountBasis() {
        PurchaseRecord correction = PurchaseRecord.correctionOf(
                record(10L, DAY, 3).withAmountBasis(AmountBasis.TOTAL), -1);

        assertThat(correction.getAmountBasis()).isNull();
        assertThat(correction.getUnitPrice()).isEqualTo(new BigDecimal("900.0000"));
    }
}
