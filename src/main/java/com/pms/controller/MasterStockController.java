package com.pms.controller;

import com.pms.dto.common.ResponseDTO;
import com.pms.dto.request.MasterChannelReleaseRequest;
import com.pms.dto.request.MasterSoldOutRequest;
import com.pms.dto.request.MasterStockModeRequest;
import com.pms.dto.request.MasterUnitStockRequest;
import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.MasterStockResult;
import com.pms.dto.response.MasterUnitStockResponse;
import com.pms.service.masterstock.MasterStockService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Master sold-out · release · unit stock · stock mode (FEATURE_2612_03 / E1~E6).
 *
 * <p>ADMIN-only via the global {@code /api/admin/**} rule (SecurityConfig). Tenant scoping is enforced in the
 * service (tenant-filtered reads).</p>
 */
@RestController
@RequestMapping("/api/admin/master-products")
@RequiredArgsConstructor
@Tag(name = "Master Stock", description = "Master sold-out, release, unit stock and stock mode API (ADMIN only)")
public class MasterStockController {

    private final MasterStockService masterStockService;

    @PostMapping("/sold-out")
    @Operation(summary = "Sell out masters", description = "E1: every option of every given master goes to 0 and is "
            + "sent to the markets. An unknown id rejects the whole request (404).")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockBatchResponse>> soldOut(
            @Valid @RequestBody MasterSoldOutRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(masterStockService.soldOut(request.getMasterIds())));
    }

    @PostMapping("/sold-out/release")
    @Operation(summary = "Release sold-out masters", description = "E2: every given master goes back to 9999; an ACTUAL master becomes ALWAYS_STOCKED. "
            + "A master no longer sold out rejects the whole request (409).")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockBatchResponse>> releaseSoldOut(
            @Valid @RequestBody MasterSoldOutRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(masterStockService.release(request.getMasterIds())));
    }

    @GetMapping("/{id}/unit-stocks")
    @Operation(summary = "Get component unit stocks", description = "E3: unit stock and intake balance per component.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterUnitStockResponse>> getUnitStocks(@PathVariable Long id) {
        return ResponseEntity.ok(ResponseDTO.success(masterStockService.getUnitStocks(id)));
    }

    @PutMapping("/{id}/unit-stocks")
    @Operation(summary = "Save component unit stocks", description = "E4: ACTUAL masters, or any master with release=true (it becomes ACTUAL); option stock is "
            + "recomputed and the moved channel stocks are sent. release=true on a master no longer sold out = 409.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockResult>> saveUnitStocks(
            @PathVariable Long id, @Valid @RequestBody MasterUnitStockRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(masterStockService.saveUnitStocks(id, request)));
    }

    @PutMapping("/{id}/stock-mode")
    @Operation(summary = "Change stock mode", description = "E5: ALWAYS_STOCKED <-> ACTUAL.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockResult>> changeStockMode(
            @PathVariable Long id, @Valid @RequestBody MasterStockModeRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(masterStockService.changeStockMode(id, request)));
    }

    @PostMapping("/{id}/channels/{listingId}/sold-out/release")
    @Operation(summary = "Release one channel", description = "E6: releases one channel listing of the master. "
            + "No body = no unit stock. A channel no longer sold out = 409.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockResult>> releaseChannelSoldOut(
            @PathVariable Long id, @PathVariable Long listingId,
            @RequestBody(required = false) @Valid MasterChannelReleaseRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(masterStockService.releaseChannel(id, listingId, request)));
    }
}
