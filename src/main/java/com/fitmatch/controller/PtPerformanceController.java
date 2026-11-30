package com.fitmatch.controller;

import com.fitmatch.common.response.ApiResponse;
import com.fitmatch.dto.pt.PtPerformanceResponse;
import com.fitmatch.service.impl.GymPtManagementServiceImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

@RestController
@RequiredArgsConstructor
public class PtPerformanceController {
    private final GymPtManagementServiceImpl trainers;

    @GetMapping("/api/pt/performance")
    @PreAuthorize("hasRole('PT')")
    public ApiResponse<PtPerformanceResponse> myPerformance(Principal actor) {
        return ApiResponse.success(trainers.myPerformance(actor.getName()));
    }
}
