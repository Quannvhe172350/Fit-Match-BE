package com.fitmatch.controller;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.response.ApiResponse;
import com.fitmatch.dto.pt.CertificationRequest;
import com.fitmatch.dto.pt.CertificationResponse;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.service.PtCertificationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/pt/certifications")
@RequiredArgsConstructor
@Tag(name = "D. PT Certifications", description = "Trainers submit certificates for their gym to review.")
@SecurityRequirement(name = "bearerAuth")
@PreAuthorize("hasRole('PT')")
public class PtCertificationController {

    private final PtCertificationService certificationService;

    @Operation(summary = "Submit a certificate for gym review")
    @PostMapping
    public ResponseEntity<ApiResponse<CertificationResponse>> add(
            @AuthenticationPrincipal UserDetails userDetails,
            @Valid @RequestBody CertificationRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(
                "Certification submitted", certificationService.add(userDetails.getUsername(), request)));
    }

    /** @deprecated UC-020: chứng chỉ do Gym quản lý. */
    @Deprecated
    @Operation(deprecated = true, summary = "[DISABLED] Cập nhật chứng chỉ",
            description = "**410 GONE (UC-020)** — Gym quản lý chứng chỉ PT qua /api/gym/pts/{ptId}/certifications.")
    @PutMapping("/{id}")
    public ResponseEntity<ApiResponse<CertificationResponse>> update(
            @AuthenticationPrincipal UserDetails userDetails,
            @PathVariable Long id,
            @Valid @RequestBody CertificationRequest request) {
        throw new BusinessException(ErrorCode.LEGACY_ENDPOINT_DISABLED);
    }

    /** @deprecated UC-020: chứng chỉ do Gym quản lý. */
    @Deprecated
    @Operation(deprecated = true, summary = "[DISABLED] Xoá chứng chỉ",
            description = "**410 GONE (UC-020)** — Gym quản lý chứng chỉ PT qua /api/gym/pts/{ptId}/certifications.")
    @DeleteMapping("/{id}")
    public ResponseEntity<ApiResponse<Void>> delete(
            @AuthenticationPrincipal UserDetails userDetails,
            @PathVariable Long id) {
        throw new BusinessException(ErrorCode.LEGACY_ENDPOINT_DISABLED);
    }

    @Operation(summary = "List the trainer's certificates and review status")
    @GetMapping
    public ResponseEntity<ApiResponse<List<CertificationResponse>>> list(
            @AuthenticationPrincipal UserDetails userDetails) {
        return ResponseEntity.ok(ApiResponse.success(certificationService.list(userDetails.getUsername())));
    }
}
