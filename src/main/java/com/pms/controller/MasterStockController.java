package com.pms.controller;

import com.pms.dto.common.ResponseDTO;
import com.pms.dto.request.MasterReleaseRequest;
import com.pms.dto.request.MasterSoldOutRequest;
import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.MasterStockResult;
import com.pms.dto.response.ReleasePreviewResponse;
import com.pms.dto.response.SoldOutPreviewResponse;
import com.pms.service.masterstock.MasterStockService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Master sold-out · release · channel pause (FEATURE_2612_03 / E1 · E2 · E6, FEATURE_2612_13 / E1P · E2P · E7) and the
 * sale stop · resume (FEATURE_2612_17).
 *
 * <p>ADMIN-only via the global {@code /api/admin/**} rule (SecurityConfig). Tenant scoping is enforced in the
 * service (tenant-filtered reads).</p>
 */
@RestController
@RequestMapping("/api/admin/master-products")
@RequiredArgsConstructor
@Tag(name = "Master Stock", description = "Master sold-out, release, sale stop and channel pause API (ADMIN only)")
public class MasterStockController {

    private final MasterStockService masterStockService;

    @PostMapping("/sold-out")
    @Operation(summary = "Sell out masters", description = "E1: an ALWAYS_STOCKED master goes to 0; an ACTUAL master "
            + "pauses its channel options (numbers kept). An unknown id rejects the whole request (404). "
            + "A stopped master rejects it too (409).")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockBatchResponse>> soldOut(
            @Valid @RequestBody MasterSoldOutRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(masterStockService.soldOut(request.getMasterIds())));
    }

    @PostMapping("/sold-out/preview")
    @Operation(summary = "Preview a sell-out", description = "E1P: actual-stock products still above 0 and the other "
            + "masters sharing them. An unknown id = 404.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<SoldOutPreviewResponse>> soldOutPreview(
            @Valid @RequestBody MasterSoldOutRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(masterStockService.soldOutPreview(request.getMasterIds())));
    }

    @PostMapping("/sold-out/release")
    @Operation(summary = "Release sold-out masters", description = "E2: an ALWAYS_STOCKED master goes back to 9999; an "
            + "ACTUAL master loses its master pause (channel pause too when reviveChannelPauses) and is recomputed. "
            + "A master no longer sold out rejects the whole request (409).")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockBatchResponse>> releaseSoldOut(
            @Valid @RequestBody MasterReleaseRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(
                masterStockService.release(request.getMasterIds(), request.revive())));
    }

    @PostMapping("/sold-out/release/preview")
    @Operation(summary = "Preview a release", description = "E2P: the channels of the masters holding a channel pause.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<ReleasePreviewResponse>> releasePreview(
            @Valid @RequestBody MasterSoldOutRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(masterStockService.releasePreview(request.getMasterIds())));
    }

    @PostMapping("/sale-stop")
    @Operation(summary = "Stop selling masters", description = "Every market gets stock 0; the stored stock stays. "
            + "A master already stopped rejects the whole request (409).")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockBatchResponse>> stopSale(
            @Valid @RequestBody MasterSoldOutRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(masterStockService.stopSale(request.getMasterIds())));
    }

    @PostMapping("/sale-resume")
    @Operation(summary = "Resume stopped masters", description = "Sale status back to SELLING plus the release of E2. "
            + "A master not stopped rejects the whole request (409).")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockBatchResponse>> resumeSale(
            @Valid @RequestBody MasterReleaseRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(
                masterStockService.resumeSale(request.getMasterIds(), request.revive())));
    }

    @PostMapping("/{id}/channels/{listingId}/sold-out/release")
    @Operation(summary = "Release one channel", description = "E6: releases one channel listing of the master. "
            + "Nothing to release = 409.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockResult>> releaseChannelSoldOut(
            @PathVariable Long id, @PathVariable Long listingId) {
        return ResponseEntity.ok(ResponseDTO.success(masterStockService.releaseChannel(id, listingId)));
    }

    @PostMapping("/{id}/channels/{listingId}/pause")
    @Operation(summary = "Pause one channel", description = "E7: every active option of the channel is paused. "
            + "ACTUAL masters only (else 400).")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockResult>> pauseChannel(
            @PathVariable Long id, @PathVariable Long listingId) {
        return ResponseEntity.ok(ResponseDTO.success(masterStockService.pauseChannel(id, listingId)));
    }
}
