package com.pms.controller;

import com.pms.dto.common.ResponseDTO;
import com.pms.dto.request.ShippingPayerRequest;
import com.pms.dto.response.ShippingPayerView;
import com.pms.service.SellerShippingPayerService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** The 「배송비 대납」 history of a seller (FEATURE_2612_10 P1 · P2 · P3). ADMIN only. */
@RestController
@RequestMapping("/api/admin/seller/{sellerId}/shipping-payers")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Seller Shipping Payers", description = "Who pays a seller's shipping cost, by month (ADMIN only)")
public class SellerShippingPayerController {

    private final SellerShippingPayerService sellerShippingPayerService;

    @GetMapping
    @Operation(summary = "List shipping payer history", description = "Newest start month first")
    @SecurityRequirement(name = "bearerAuth")
    @ApiResponse(responseCode = "200", description = "History rows")
    @ApiResponse(responseCode = "401", description = "Authentication required")
    @ApiResponse(responseCode = "403", description = "Permission denied (ADMIN role required)")
    @ApiResponse(responseCode = "404", description = "Seller not found")
    public ResponseEntity<ResponseDTO<List<ShippingPayerView>>> list(@PathVariable Long sellerId) {
        return ResponseEntity.ok(ResponseDTO.success(sellerShippingPayerService.list(sellerId)));
    }

    @PutMapping
    @Operation(summary = "Save a shipping payer row",
            description = "Overwrites the row of the same month; payerSellerId null = the seller pays its own")
    @SecurityRequirement(name = "bearerAuth")
    @ApiResponse(responseCode = "200", description = "History rows after the save")
    @ApiResponse(responseCode = "400", description = "Bad month, self as payer, or a chained/mutual payer")
    @ApiResponse(responseCode = "401", description = "Authentication required")
    @ApiResponse(responseCode = "403", description = "Permission denied (ADMIN role required)")
    @ApiResponse(responseCode = "404", description = "Seller or payer seller not found")
    public ResponseEntity<ResponseDTO<List<ShippingPayerView>>> save(@PathVariable Long sellerId,
                                                                     @Valid @RequestBody ShippingPayerRequest request) {
        return ResponseEntity.ok(ResponseDTO.success(sellerShippingPayerService.save(sellerId, request)));
    }

    @DeleteMapping("/{payerId}")
    @Operation(summary = "Delete a shipping payer row")
    @SecurityRequirement(name = "bearerAuth")
    @ApiResponse(responseCode = "200", description = "History rows after the delete")
    @ApiResponse(responseCode = "400", description = "The delete would chain payers")
    @ApiResponse(responseCode = "401", description = "Authentication required")
    @ApiResponse(responseCode = "403", description = "Permission denied (ADMIN role required)")
    @ApiResponse(responseCode = "404", description = "Row not found for this seller")
    public ResponseEntity<ResponseDTO<List<ShippingPayerView>>> delete(@PathVariable Long sellerId,
                                                                       @PathVariable Long payerId) {
        return ResponseEntity.ok(ResponseDTO.success(sellerShippingPayerService.delete(sellerId, payerId)));
    }
}
