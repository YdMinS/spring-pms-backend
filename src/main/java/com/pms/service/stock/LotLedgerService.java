package com.pms.service.stock;

import com.pms.domain.Product;
import com.pms.domain.PurchaseRecord;
import com.pms.domain.Seller;
import com.pms.domain.StockMovement;
import com.pms.dto.response.StockBalanceView;
import com.pms.dto.response.StockDailyRowView;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Lots (incoming rows) and the debts that come from using another seller's lot (FEATURE_2610_19).
 *
 * <p>🔴 <b>The only place</b> that decides which lot a row uses and how much one seller owes another. Callers write one
 * ledger row and call {@link #rebuild}; they never pick a lot themselves (FEATURE_2612_06 D24 · D30).
 *
 * <ul>
 *   <li>Outbound (D32 ~ D35 · D44 · D48 · D116 ① ⑦): own lots first oldest first, then everybody else's dearest
 *       first, ties = decided before undecided, then seller rank (last month's gross sales), then oldest.</li>
 *   <li>Disposal / adjust − (D50 · D116 ③ · D131): the row seller's own lots only, oldest first — never an undecided
 *       lot, not even an assigned share of one.</li>
 *   <li>Return (D139 · D140 · D142): back into the order line's own lots dearest first; everything else becomes a
 *       new lot of the order seller.</li>
 *   <li>Undecided lots (D130 · D131): owners are the assigned purchase records; the split of the outgoing rows is a
 *       calculation result rewritten by {@link #rebuild}.</li>
 *   <li>Debts (D33 · D132 · D136 · D137): a calculation result rewritten per product by {@link #rebuild}.</li>
 * </ul>
 *
 * <p>⚠️ Stock link off (D65 · FEATURE_2612_06 D32): {@link #rebuild} writes nothing — the ledger keeps today's rows and
 * no debt arises.
 *
 * <p>❌ Never edit a ledger row's quantity or source (D125). The only columns that change later are the seller
 * ({@link #moveOwner}, D149), the unit price, which is typed on the debt screen (D141 · D143), by
 * 「일별 입출고 내역」 [매입가 넣기] (FEATURE_2611_16 D6) and its row popup (FEATURE_2611_17 D5 · D17), or filled
 * from the product's registered price while empty ({@code BasePriceFillService}, FEATURE_2611_17 D22), and the day,
 * corrected by an admin ({@code StockDateEditService}, FEATURE_2611_21 D11). The pieces of a row live in
 * {@code stock_allocation} and are rewritten by {@link #rebuild}, which also sets an order outbound row's seller to the
 * order seller (FEATURE_2612_06 D30 · D41); a person's fill adds a pinned piece ({@code StockFillService},
 * FEATURE_2612_06 D33 · D36).
 */
public interface LotLedgerService {

    /**
     * What a disposal or adjust − of {@code seller} could take now (FEATURE_2611_22 D34 · FEATURE_2612_06 D40): Σ left of {@code seller}'s own lots with a decided
     * seller — never an undecided lot, not even an assigned share of one.
     */
    int ownLeft(Product product, Seller seller);

    /**
     * The lots of one product that may fill an empty order outbound row and still have at least one piece left
     * (FEATURE_2611_22 D4 · D15 · D18): {@link StockMovement#isFillLot} rows, D108 order (day, then record order), each
     * with its left = its combined quantity + Σ quantity of the pieces of that lot (FEATURE_2612_06 R12).
     */
    List<LotLeft> fillLots(Long productId);

    /** One lot {@link #fillLots} returns and what is left of it. */
    record LotLeft(StockMovement lot, int left) {}

    /**
     * The notice lines of the debts the given outbound rows of one product have now (D49 · D137) — 「○○ 재고 N개
     * 사용(채무 ₩M)」 per debt row, per row id. Call after {@link #rebuild} (FEATURE_2612_06 D24).
     */
    Map<Long, List<String>> notices(Long productId, Collection<Long> outRowIds);

    /**
     * Purchase-price amount of outgoing rows (D123 ② · D136 ③), per row id: Σ pieces × (the lot's or share's unit
     * price, else that owner's dearest priced lot just before the row, or just before its lot when the lot is newer —
     * a row filled later, FEATURE_2611_22 D33). null = 「미기입」 — a piece had no price, an undecided piece had none, or
     * the row used no lot (D48 ③).
     */
    Map<Long, BigDecimal> outgoingAmounts(Long productId, Collection<Long> outRowIds);

    /**
     * The same pieces as {@link #outgoingAmounts}, per row id, with what is behind the amount (FEATURE_2611_17 D16 ·
     * D22): each piece's unit price and count (same prices merged), whether a piece's price was filled from the
     * registered price, and the amount. {@link OutgoingPrice#UNKNOWN} = 「미기입」.
     */
    Map<Long, OutgoingPrice> outgoingPrices(Long productId, Collection<Long> outRowIds);

    /** What {@link #outgoingPrices} returns for one outgoing row. unitPrices and amount are null together. */
    record OutgoingPrice(List<StockDailyRowView.UnitCount> unitPrices, boolean priceFromBase, BigDecimal amount) {
        public static final OutgoingPrice UNKNOWN = new OutgoingPrice(null, false, null);
    }

    /**
     * Purchase-price value of 「재고 조회」 lines (FEATURE_2611_02 D23 · D30 ~ D32 · D25), per given line: the pieces of
     * that product still left whose owner is the line's seller (null = the undecided part) × their unit price — a
     * decided owner's piece without a price takes that owner's dearest priced piece left now, an undecided piece takes
     * none. Σ is scaled to the line's {@code onHand} when the two counts differ, then rounded once to 2 decimals
     * (HALF_UP). onHand 0 = 0 · onHand < 0, a piece without a price or no piece left = null (「미기입」). One ledger load
     * per product (D33).
     */
    Map<StockBalanceView, BigDecimal> stockAmounts(Collection<StockBalanceView> lines);

    /**
     * A receipt's payer changed (D101 · D149) or 「판매자 바꾸기」 moved rows and 「영수증 없음」 shares (FEATURE_2611_01
     * D7): the given lots and shares take the new owner and every touched product is rebuilt (FEATURE_2612_06 D25 ·
     * D41).
     */
    void moveOwner(Collection<StockMovement> lots, Collection<PurchaseRecord> shares, Seller newOwner);

    /**
     * Rewrites every outgoing and return row's pieces ({@code stock_allocation}), the undecided shares used, the debts
     * and the order costs of one product (FEATURE_2612_06 D24 · D31), in day then record order. Nothing when the stock
     * link is off (D32).
     */
    void rebuild(Long productId);
}
