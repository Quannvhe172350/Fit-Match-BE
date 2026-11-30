package com.fitmatch.controller;

import com.fitmatch.common.response.ApiResponse;
import com.fitmatch.service.SessionPtAddonService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import java.time.LocalTime;
import java.util.List;

@RestController @RequestMapping("/api") @RequiredArgsConstructor @Validated
@PreAuthorize("hasRole('CUSTOMER')")
public class SessionPtAddonController {
    private final SessionPtAddonService service;
    public record Selection(@NotNull @Positive Long ptId, @NotNull LocalTime slotStart, @Min(0) @Max(4) int extraHours,
                            @Min(0) @Max(4) int extraBlocks,
                            java.math.BigDecimal expectedAmount) {
        SessionPtAddonService.Request request() {
            return new SessionPtAddonService.Request(ptId, slotStart, extraHours, extraBlocks);
        }
    }
    @PostMapping("/sessions/{id}/pt-addons/quote")
    public ApiResponse<SessionPtAddonService.Quote> quote(@AuthenticationPrincipal UserDetails user, @PathVariable Long id, @Valid @RequestBody Selection selection) {
        return ApiResponse.success(service.quote(user.getUsername(), id, selection.request()));
    }
    @PostMapping("/sessions/{id}/pt-addons")
    public ApiResponse<SessionPtAddonService.Response> create(@AuthenticationPrincipal UserDetails user, @PathVariable Long id,
            @Valid @RequestBody Selection selection, @RequestHeader("Idempotency-Key") @NotBlank @Size(max=80) String key) {
        return ApiResponse.success(service.create(user.getUsername(), id, selection.request(), key, selection.expectedAmount()));
    }
    @GetMapping("/sessions/{id}/pt-addons")
    public ApiResponse<List<SessionPtAddonService.Response>> list(@AuthenticationPrincipal UserDetails user, @PathVariable Long id) {
        return ApiResponse.success(service.list(user.getUsername(), id));
    }
    @GetMapping("/session-pt-addons/{id}")
    public ApiResponse<SessionPtAddonService.Response> get(@AuthenticationPrincipal UserDetails user, @PathVariable Long id) {
        return ApiResponse.success(service.get(user.getUsername(), id));
    }
    @PostMapping("/session-pt-addons/{id}/cancel")
    public ApiResponse<SessionPtAddonService.Response> cancel(@AuthenticationPrincipal UserDetails user, @PathVariable Long id) {
        return ApiResponse.success(service.cancel(user.getUsername(), id));
    }
}
