package com.pms.controller;

import com.pms.dto.common.ResponseDTO;
import com.pms.dto.request.ExtraParcelRequest;
import com.pms.service.ExtraParcelService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Extra box labels of a delivery bundle — ADMIN only (FEATURE_2611_35 D14 · D19).
 *
 * <p>Both paths change only our own parcel records; the marketplace and the carrier are not called (D22).
 *
 * @see ExtraParcelService
 */
@RestController
@RequestMapping("/api/admin/shipment-parcels")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class ShipmentParcelController {

    private final ExtraParcelService extraParcelService;

    /** Adds extra box labels to a shipped bundle (D14). 404 = unknown bundle · 400 = no representative. */
    @PostMapping
    public ResponseEntity<ResponseDTO<Void>> addExtras(@Valid @RequestBody ExtraParcelRequest request) {
        extraParcelService.add(request);
        return ResponseEntity.ok(ResponseDTO.success(null));
    }

    /** Deletes one extra box label (D19 · D22). 404 = unknown parcel · 400 = representative or packed. */
    @DeleteMapping("/{parcelId}")
    public ResponseEntity<ResponseDTO<Void>> delete(@PathVariable Long parcelId) {
        extraParcelService.delete(parcelId);
        return ResponseEntity.ok(ResponseDTO.success(null));
    }
}
