package com.pms.controller;

import com.pms.dto.common.ResponseDTO;
import com.pms.dto.request.ActualStockMethodRequest;
import com.pms.dto.request.ActualStockOffRequest;
import com.pms.dto.request.ActualStockOnRequest;
import com.pms.dto.request.ActualStockProductsRequest;
import com.pms.dto.request.SalePauseClearRequest;
import com.pms.dto.response.ActualStockOffPreviewResponse;
import com.pms.dto.response.ActualStockOnPreviewResponse;
import com.pms.dto.response.MasterStockBatchResponse;
import com.pms.dto.response.ProductActualStockResponse;
import com.pms.service.masterstock.MasterStockService;
import com.pms.service.masterstock.ProductActualStockService;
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
 * Product actual stock: switch on · switch off · counting method · read, and selling paused options again
 * (FEATURE_2612_13 / E8 ~ E14).
 *
 * <p>ADMIN-only via the global {@code /api/admin/**} rule (SecurityConfig). Tenant scoping is enforced in the
 * service (tenant-filtered reads).</p>
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@Tag(name = "Product Actual Stock", description = "Product actual stock and sale pause API (ADMIN only)")
public class ProductActualStockController {

    private final ProductActualStockService productActualStockService;
    private final MasterStockService masterStockService;

    @PostMapping("/actual-stock/on/preview")
    @Operation(summary = "Preview a switch-on", description = "E8: the products, the masters changing with them and "
            + "the seller balances (stock link off only). An unknown product = 404.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<ActualStockOnPreviewResponse>> onPreview(
            @Valid @RequestBody ActualStockProductsRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(productActualStockService.onPreview(request.getProductIds())));
    }

    @PostMapping("/actual-stock/on")
    @Operation(summary = "Switch the actual stock on", description = "E9: marks the products, recomputes and sends "
            + "the moved channel stock. Already on = 400.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockBatchResponse>> turnOn(
            @Valid @RequestBody ActualStockOnRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(productActualStockService.turnOn(request)));
    }

    @PostMapping("/actual-stock/off/preview")
    @Operation(summary = "Preview a switch-off", description = "E10: the masters using the products and which of "
            + "them become always stocked. A product not on = 400.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<ActualStockOffPreviewResponse>> offPreview(
            @Valid @RequestBody ActualStockProductsRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(productActualStockService.offPreview(request.getProductIds())));
    }

    @PostMapping("/actual-stock/off")
    @Operation(summary = "Switch the actual stock off", description = "E11: the products are counted as always in "
            + "stock. releaseMasterId no longer in releaseMasterState = 409.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockBatchResponse>> turnOff(
            @Valid @RequestBody ActualStockOffRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(productActualStockService.turnOff(request)));
    }

    @GetMapping("/products/{productId}/actual-stock")
    @Operation(summary = "Get the actual stock of a product", description = "E12: method, numbers and masters.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<ProductActualStockResponse>> getActualStock(@PathVariable Long productId) {
        return ResponseEntity.ok(ResponseDTO.success(productActualStockService.get(productId)));
    }

    @PutMapping("/products/{productId}/actual-stock/method")
    @Operation(summary = "Change the counting method", description = "E13: integrated <-> per seller, recomputed "
            + "without input. Not on or the same method = 400.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockBatchResponse>> changeMethod(
            @PathVariable Long productId, @Valid @RequestBody ActualStockMethodRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(productActualStockService.changeMethod(productId, request)));
    }

    @PostMapping("/sale-pauses/clear")
    @Operation(summary = "Sell paused options again", description = "E14: clears the sale pause of the channel "
            + "options and recomputes their masters.")
    @SecurityRequirement(name = "bearerAuth")
    public ResponseEntity<ResponseDTO<MasterStockBatchResponse>> clearSalePauses(
            @Valid @RequestBody SalePauseClearRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(
                masterStockService.clearSalePauses(request.getListingOptionIds())));
    }
}
