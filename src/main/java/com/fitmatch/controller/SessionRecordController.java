package com.fitmatch.controller;

import com.fitmatch.common.response.ApiResponse;
import com.fitmatch.dto.ticket.AttendanceRequest;
import com.fitmatch.dto.ticket.SessionNoteRequest;
import com.fitmatch.dto.ticket.TrainingSessionResponse;
import com.fitmatch.service.SessionRecordService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class SessionRecordController {
    private final SessionRecordService records;

    @PostMapping("/api/sessions/{id}/attendance/qr")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ApiResponse<SessionRecordService.AttendanceQr> issueQr(@PathVariable Long id,
            @AuthenticationPrincipal UserDetails user) {
        return ApiResponse.success(records.issueQr(user.getUsername(), id));
    }

    @PostMapping("/api/gym/sessions/{id}/attendance/confirm-qr")
    @PreAuthorize("hasRole('GYM_OPERATOR')")
    public ApiResponse<TrainingSessionResponse> confirmQr(@PathVariable Long id,
            @Valid @RequestBody AttendanceQrRequest request, @AuthenticationPrincipal UserDetails user) {
        return ApiResponse.success(records.confirmQr(user.getUsername(), id, request.code()));
    }

    public record AttendanceQrRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Pattern(regexp = "FMATT:[A-Za-z0-9_-]{32}") String code) {}

    @PostMapping("/api/sessions/{id}/attendance/check-in")
    @PreAuthorize("hasAnyRole('GYM_OPERATOR','PT')")
    public ApiResponse<TrainingSessionResponse> checkIn(@PathVariable Long id,
            @AuthenticationPrincipal UserDetails user) {
        return ApiResponse.success(records.checkIn(user.getUsername(), id, isGymOperator(user)));
    }

    @PostMapping("/api/sessions/{id}/attendance/check-out")
    @PreAuthorize("hasAnyRole('GYM_OPERATOR','PT')")
    public ApiResponse<TrainingSessionResponse> checkOut(@PathVariable Long id,
            @AuthenticationPrincipal UserDetails user) {
        return ApiResponse.success(records.checkOut(user.getUsername(), id, isGymOperator(user)));
    }

    private boolean isGymOperator(UserDetails user) {
        return user.getAuthorities().stream().anyMatch(role -> role.getAuthority().equals("ROLE_GYM_OPERATOR"));
    }

    @PutMapping("/api/gym/sessions/{id}/attendance")
    @PreAuthorize("hasRole('GYM_OPERATOR')")
    public ApiResponse<TrainingSessionResponse> attendance(@PathVariable Long id,
            @Valid @RequestBody AttendanceRequest request, @AuthenticationPrincipal UserDetails user) {
        return ApiResponse.success(records.attendance(user.getUsername(), id, request));
    }

    @PutMapping("/api/sessions/{id}/note")
    @PreAuthorize("hasAnyRole('CUSTOMER','PT')")
    public ApiResponse<TrainingSessionResponse> note(@PathVariable Long id,
            @Valid @RequestBody SessionNoteRequest request, @AuthenticationPrincipal UserDetails user) {
        return ApiResponse.success(records.note(user.getUsername(), id, request.note()));
    }
}
