package com.fitmatch.controller;

import com.fitmatch.common.response.ApiResponse;
import com.fitmatch.dto.gym.GymPricingLimitsResponse;
import com.fitmatch.service.support.GymPricingPolicy;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/gym/pricing-limits")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
@PreAuthorize("hasRole('GYM_OPERATOR')")
public class GymPricingController {

    private final GymPricingPolicy gymPricingPolicy;

    @GetMapping
    @Operation(summary = "Giới hạn giá vé và phụ phí PT do admin cấu hình, đơn vị VND")
    public ResponseEntity<ApiResponse<GymPricingLimitsResponse>> limits() {
        return ResponseEntity.ok(ApiResponse.success(gymPricingPolicy.limits()));
    }
}
