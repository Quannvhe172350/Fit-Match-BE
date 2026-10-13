package com.fitmatch.controller;

import com.fitmatch.common.response.ApiResponse;
import com.fitmatch.service.PtScheduleService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;

@RestController @RequestMapping("/api") @RequiredArgsConstructor
public class PtScheduleController {
    private final PtScheduleService service;
    @GetMapping("/marketplace/pts/{id}/schedule")
    public ApiResponse<PtScheduleService.Schedule> publicSchedule(@PathVariable Long id, @RequestParam(required=false) Long branchId,
            @RequestParam @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate to) {
        return ApiResponse.success(service.publicSchedule(id,branchId,from,to));
    }
    @GetMapping("/pt/schedule") @PreAuthorize("hasRole('PT')")
    public ApiResponse<PtScheduleService.Schedule> own(@AuthenticationPrincipal UserDetails user, @RequestParam(required=false) Long branchId,
            @RequestParam @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate to) {
        return ApiResponse.success(service.ownSchedule(user.getUsername(),branchId,from,to));
    }
    @GetMapping("/gym/pts/{id}/schedule") @PreAuthorize("hasRole('GYM_OPERATOR')")
    public ApiResponse<PtScheduleService.Schedule> gym(@AuthenticationPrincipal UserDetails user, @PathVariable Long id,
            @RequestParam(required=false) Long branchId,
            @RequestParam @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate to) {
        return ApiResponse.success(service.gymSchedule(user.getUsername(),id,branchId,from,to));
    }
}
