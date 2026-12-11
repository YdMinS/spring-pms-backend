package com.pms.domain;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.TenantId;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * One piece of an outgoing or return row per lot (FEATURE_2612_06 D30 · D41): how many pieces of the row came out of
 * (or went back into) which lot, whose goods they were and at what unit price.
 *
 * <p>🔴 Written only by {@code LotLedgerService.rebuild} (pinned pieces also by {@code StockFillService.fill}, 02).
 *
 * <p>❌ Never edited in place — the product's pieces are deleted and written again.
 *
 * <p>{@code quantity} sign: an outgoing row's piece is negative, a return row's piece is positive.
 * {@code lotMovement} = the lot taken from or returned into; a return that became a new lot points at itself.
 */
@Entity
@Table(name = "stock_allocation")
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
public class StockAllocation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @TenantId
    @Column(name = "tenant_id", nullable = false)
    private Long tenantId;

    /** The unit a rebuild rewrites. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id", nullable = false)
    private Product product;

    /** The outgoing row or the return row this piece belongs to. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "movement_id", nullable = false)
    private StockMovement movement;

    /** The lot taken from or returned into; a return piece that became a new lot = the return row itself. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lot_movement_id", nullable = false)
    private StockMovement lotMovement;

    /** The share of an undecided lot this piece came from; null = the undecided part, or not an undecided lot. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "share_record_id")
    private PurchaseRecord shareRecord;

    /** Whose goods the piece was (D41); null = the undecided part of an undecided lot. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "owner_seller_id")
    private Seller ownerSeller;

    /** Signed: an outgoing row's piece is negative, a return row's piece positive. */
    @Column(nullable = false)
    private int quantity;

    /** The piece's own unit price (lot · share · new lot of a return); null = empty. */
    @Column(name = "unit_price", precision = 15, scale = 4)
    private BigDecimal unitPrice;

    /**
     * When {@link #unitPrice} is empty: the owner's dearest priced piece left just before the row (2610_19 D136 ①);
     * null when there is none.
     */
    @Column(name = "fallback_unit_price", precision = 15, scale = 4)
    private BigDecimal fallbackUnitPrice;

    /** Set when a person filled this piece (R8 · D33) — a rebuild keeps it first. */
    @Column(name = "filled_at")
    private LocalDateTime filledAt;

    /** Who filled it (authentication principal = email); null with {@link #filledAt}. */
    @Column(name = "filled_by", length = 100)
    private String filledBy;

    /** A piece a person filled (R8 · D33). */
    public boolean isPinned() {
        return filledAt != null;
    }

    /** The unit price a debt of this piece uses: its own price, else the fallback. */
    public BigDecimal debtUnitPrice() {
        return unitPrice != null ? unitPrice : fallbackUnitPrice;
    }
}
