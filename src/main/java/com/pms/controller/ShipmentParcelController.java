package com.pms.controller;

import com.pms.dto.common.ResponseDTO;
import com.pms.dto.request.ExtraParcelRequest;
import com.pms.dto.request.MarketDirectInvoiceRequest;
import com.pms.dto.request.ParcelCarrierRequest;
import com.pms.service.ExtraParcelService;
import com.pms.service.MarketDirectInvoiceService;
import com.pms.service.ParcelCarrierService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Extra box labels, market-direct invoices and hand-picked carriers of parcels — ADMIN only (FEATURE_2611_35 D14 · D19 ·
 * FEATURE_2612_02 D10 · FEATURE_2612_01 D10).
 *
 * <p>Every path changes only our own parcel records; the marketplace and the carrier are not called (D22).
 *
 * @see ExtraParcelService
 */
@RestController
@RequestMapping("/api/admin/shipment-parcels")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class ShipmentParcelController {

    private final ExtraParcelService extraParcelService;
    private final MarketDirectInvoiceService marketDirectInvoiceService;
    private final ParcelCarrierService parcelCarrierService;

    /** Adds extra box labels to a shipped bundle (D14). 404 = unknown bundle · 400 = no representative. */
    @PostMapping
    public ResponseEntity<ResponseDTO<Void>> addExtras(@Valid @RequestBody ExtraParcelRequest request) {
        extraParcelService.add(request);
        return ResponseEntity.ok(ResponseDTO.success(null));
    }

    /**
     * Registers the real invoice of a market-direct Coupang bundle (FEATURE_2612_02 D10). 404 = unknown bundle · 400 =
     * not Coupang · no 777777777777 representative · placeholder values.
     */
    @PostMapping("/market-direct")
    public ResponseEntity<ResponseDTO<Void>> registerMarketDirect(
            @Valid @RequestBody MarketDirectInvoiceRequest request) {
        marketDirectInvoiceService.register(request);
        return ResponseEntity.ok(ResponseDTO.success(null));
    }

    /**
     * Writes a carrier picked by hand on parcels, or clears it (FEATURE_2612_01 D10 · D17). 404 = unknown parcel · 400 =
     * unused, carrier already set, or code not registered.
     */
    @PutMapping("/carrier")
    public ResponseEntity<ResponseDTO<Void>> assignCarrier(@Valid @RequestBody ParcelCarrierRequest request) {
        parcelCarrierService.assign(request);
        return ResponseEntity.ok(ResponseDTO.success(null));
    }

    /** Deletes one extra box label (D19 · D22). 404 = unknown parcel · 400 = representative or packed. */
    @DeleteMapping("/{parcelId}")
    public ResponseEntity<ResponseDTO<Void>> delete(@PathVariable Long parcelId) {
        extraParcelService.delete(parcelId);
        return ResponseEntity.ok(ResponseDTO.success(null));
    }
}
