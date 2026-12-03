package com.pms.controller;

import com.pms.dto.common.ResponseDTO;
import com.pms.dto.response.ShippingCostByChannelResponse;
import com.pms.dto.response.ShippingCostDateRow;
import com.pms.dto.response.ShippingCostUnknownRow;
import com.pms.service.shipping.ShippingCostService;
import com.pms.service.shipping.ShippingCostUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 「택배비 내역」 API — ADMIN only (FEATURE_2611_35 D1 · D20 · D23).
 *
 * <p>Local DB only — no marketplace call. Period defaults are {@code to} = today and {@code from} = first day of that
 * month; {@code from} after {@code to} is 400 ({@code IllegalArgumentException} → {@code GlobalExceptionHandler}).
 */
@RestController
@RequestMapping("/api/admin/shipping-costs")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class ShippingCostController {

    private final ShippingCostService shippingCostService;

    /** Counts and charges per seller and channel, with the period total. */
    @GetMapping("/by-channel")
    public ResponseEntity<ResponseDTO<ShippingCostByChannelResponse>> byChannel(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ResponseEntity.ok(ResponseDTO.success(shippingCostService.byChannel(from, to)));
    }

    /** Counts and charges per day or month of the period, empty periods included, optionally for one seller / channel. */
    @GetMapping("/by-date")
    public ResponseEntity<ResponseDTO<List<ShippingCostDateRow>>> byDate(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "DAY") ShippingCostUnit unit,
            @RequestParam(required = false) Long sellerId,
            @RequestParam(required = false) Long accountId) {
        return ResponseEntity.ok(ResponseDTO.success(
                shippingCostService.byDate(from, to, unit, sellerId, accountId)));
    }

    /** The 「금액 모름」 parcels of the period, optionally for one seller / channel (FEATURE_2612_01 D1 · D2). */
    @GetMapping("/unknown-amounts")
    public ResponseEntity<ResponseDTO<List<ShippingCostUnknownRow>>> unknownAmounts(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long sellerId,
            @RequestParam(required = false) Long accountId) {
        return ResponseEntity.ok(ResponseDTO.success(
                shippingCostService.unknownAmounts(from, to, sellerId, accountId)));
    }
}
