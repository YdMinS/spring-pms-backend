package com.pms.controller;

import com.pms.dto.common.ResponseDTO;
import com.pms.dto.request.ShippingCostSettingRequest;
import com.pms.dto.response.ShippingCostSettingResponse;
import com.pms.service.shipping.ShippingCostSettingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Shipping cost VAT settings (FEATURE_2612_10 S1 · S2 · D9). ADMIN only. */
@RestController
@RequestMapping("/api/admin/shipping-cost-settings")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Shipping Cost Settings", description = "Tenant shipping cost VAT settings (ADMIN only)")
public class ShippingCostSettingController {

    private final ShippingCostSettingService shippingCostSettingService;

    @GetMapping
    @Operation(summary = "Get shipping cost settings", description = "Carrier/box VAT flags + whether any payer is designated")
    @SecurityRequirement(name = "bearerAuth")
    @ApiResponse(responseCode = "200", description = "Settings")
    @ApiResponse(responseCode = "401", description = "Authentication required")
    @ApiResponse(responseCode = "403", description = "Permission denied (ADMIN role required)")
    public ResponseEntity<ResponseDTO<ShippingCostSettingResponse>> get() {
        return ResponseEntity.ok(ResponseDTO.success(shippingCostSettingService.get()));
    }

    @PutMapping
    @Operation(summary = "Update shipping cost settings", description = "Both carrierVat and boxVat are required")
    @SecurityRequirement(name = "bearerAuth")
    @ApiResponse(responseCode = "200", description = "Saved settings")
    @ApiResponse(responseCode = "400", description = "Missing flag")
    @ApiResponse(responseCode = "401", description = "Authentication required")
    @ApiResponse(responseCode = "403", description = "Permission denied (ADMIN role required)")
    public ResponseEntity<ResponseDTO<ShippingCostSettingResponse>> update(
            @Valid @RequestBody ShippingCostSettingRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(shippingCostSettingService.update(request)));
    }
}
