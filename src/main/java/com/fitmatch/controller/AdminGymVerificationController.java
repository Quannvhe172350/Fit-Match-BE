package com.fitmatch.controller;

import com.fitmatch.common.enums.VerificationStatus;
import com.fitmatch.common.response.ApiResponse;
import com.fitmatch.common.response.PageResponse;
import com.fitmatch.dto.admin.RejectRequest;
import com.fitmatch.dto.gym.GymProfileResponse;
import com.fitmatch.service.AdminGymVerificationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/gym-verifications")
@RequiredArgsConstructor
@Tag(name = "F. Admin - Gym Verification", description = "Duyệt xác minh Gym (UC-45, UC-46). Yêu cầu ROLE_ADMIN.")
@SecurityRequirement(name = "bearerAuth")
@PreAuthorize("hasRole('ADMIN')")
public class AdminGymVerificationController {

    private final AdminGymVerificationService service;

    @Operation(
            summary = "UC-45 — Danh sách yêu cầu xác minh Gym",
            description = "Actor: **Admin**. Tìm hồ sơ theo tên gym hoặc tài khoản, kết hợp lọc trạng thái và phân trang.")
    @GetMapping
    public ResponseEntity<ApiResponse<PageResponse<GymProfileResponse>>> list(
            @Parameter(description = "Trạng thái xác minh")
            @RequestParam(required = false) VerificationStatus status,
            @RequestParam(required = false) String search,
            @PageableDefault(size = 20, sort = "id") Pageable pageable) {
        return ResponseEntity.ok(ApiResponse.success(service.list(status, search, pageable)));
    }

    @Operation(
            summary = "UC-45 — Chi tiết yêu cầu xác minh Gym",
            description = "Actor: **Admin**. Xem chi tiết hồ sơ Gym kèm tài liệu. Lỗi: 404 không tồn tại.")
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<GymProfileResponse>> detail(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.success(service.detail(id)));
    }

    @Operation(
            summary = "UC-46 — Duyệt xác minh Gym",
            description = "Actor: **Admin**. PENDING -> APPROVED, kích hoạt marketplace, nâng tài khoản ROLE_GYM_OPERATOR. Lỗi: 409 không ở PENDING; 404 không tồn tại.")
    @PostMapping("/{id}/approve")
    public ResponseEntity<ApiResponse<GymProfileResponse>> approve(
            @PathVariable Long id, @AuthenticationPrincipal UserDetails actor) {
        return ResponseEntity.ok(ApiResponse.success("Gym verification approved",
                service.approve(id, actor.getUsername())));
    }

    @Operation(
            summary = "UC-46 — Từ chối xác minh Gym",
            description = "Actor: **Admin**. PENDING -> REJECTED kèm lý do (Gym có thể nộp lại - UC-43). Lỗi: 409 không ở PENDING; 404 không tồn tại.")
    @PostMapping("/{id}/reject")
    public ResponseEntity<ApiResponse<GymProfileResponse>> reject(
            @PathVariable Long id,
            @Valid @RequestBody RejectRequest request,
            @AuthenticationPrincipal UserDetails actor) {
        return ResponseEntity.ok(ApiResponse.success("Gym verification rejected",
                service.reject(id, request.getReason(), actor.getUsername())));
    }

    @Operation(
            summary = "UC-013 — Yêu cầu bổ sung hồ sơ Gym",
            description = "Actor: **Admin**. PENDING -> REQUIRES_INFO kèm ghi chú; Gym bổ sung và nộp lại (resubmit). Lỗi: 409 không ở PENDING; 404 không tồn tại.")
    @PostMapping("/{id}/request-info")
    public ResponseEntity<ApiResponse<GymProfileResponse>> requestInfo(
            @PathVariable Long id,
            @Valid @RequestBody RejectRequest request,
            @AuthenticationPrincipal UserDetails actor) {
        return ResponseEntity.ok(ApiResponse.success("Additional information requested",
                service.requestInfo(id, request.getReason(), actor.getUsername())));
    }

    @Operation(
            summary = "UC-014 — Đình chỉ Gym",
            description = "Actor: **Admin**. APPROVED -> SUSPENDED kèm lý do; Gym bị ẩn khỏi marketplace và không quản lý được catalog. Lỗi: 409 không ở APPROVED; 404 không tồn tại.")
    @PostMapping("/{id}/suspend")
    public ResponseEntity<ApiResponse<GymProfileResponse>> suspend(
            @PathVariable Long id,
            @Valid @RequestBody RejectRequest request,
            @AuthenticationPrincipal UserDetails actor) {
        return ResponseEntity.ok(ApiResponse.success("Gym suspended",
                service.suspend(id, request.getReason(), actor.getUsername())));
    }

    @Operation(
            summary = "Bug S2-01 — Yêu cầu Gym xác minh lại địa chỉ",
            description = """
                    Actor: **Admin**. Dùng khi địa chỉ không đúng chuẩn (thiếu quận/huyện, viết \
                    tắt, không geocode được) nên khách tìm không ra phòng gym.

                    KHÔNG đổi verificationStatus và không ẩn gym khỏi marketplace — chỉ đặt \
                    `addressVerified = false` kèm ghi chú và gửi thông báo cho Gym Operator. \
                    Cờ tự trở lại true khi gym lưu địa chỉ mới. Lỗi: 404 không tồn tại.""")
    @PostMapping("/{id}/request-address-recheck")
    public ResponseEntity<ApiResponse<GymProfileResponse>> requestAddressRecheck(
            @PathVariable Long id,
            @Valid @RequestBody RejectRequest request,
            @AuthenticationPrincipal UserDetails actor) {
        return ResponseEntity.ok(ApiResponse.success("Address re-verification requested",
                service.requestAddressRecheck(id, request.getReason(), actor.getUsername())));
    }

    @Operation(
            summary = "UC-014 — Kích hoạt lại Gym bị đình chỉ",
            description = "Actor: **Admin**. SUSPENDED -> APPROVED, hiển thị lại trên marketplace. Lỗi: 409 không ở SUSPENDED; 404 không tồn tại.")
    @PostMapping("/{id}/reactivate")
    public ResponseEntity<ApiResponse<GymProfileResponse>> reactivate(
            @PathVariable Long id, @AuthenticationPrincipal UserDetails actor) {
        return ResponseEntity.ok(ApiResponse.success("Gym reactivated",
                service.reactivate(id, actor.getUsername())));
    }
}
