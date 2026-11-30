package com.fitmatch.service;

import com.fitmatch.common.enums.VerificationStatus;
import com.fitmatch.common.response.PageResponse;
import com.fitmatch.dto.gym.GymProfileResponse;
import org.springframework.data.domain.Pageable;

public interface AdminGymVerificationService {

    /** UC-45: tìm hồ sơ gym theo tên hoặc tài khoản, với bộ lọc trạng thái tùy chọn. */
    PageResponse<GymProfileResponse> list(VerificationStatus status, String search, Pageable pageable);

    /** UC-45: xem chi tiết một yêu cầu xác minh Gym (kèm tài liệu). */
    GymProfileResponse detail(Long profileId);

    /** UC-46: duyệt — chỉ khi PENDING -> APPROVED + active + nâng role ROLE_GYM_OPERATOR. */
    GymProfileResponse approve(Long profileId, String actorUsername);

    /** UC-46: từ chối — chỉ khi PENDING -> REJECTED + lý do. */
    GymProfileResponse reject(Long profileId, String reason, String actorUsername);

    /** UC-013: yêu cầu bổ sung hồ sơ — chỉ khi PENDING -> REQUIRES_INFO + ghi chú review. */
    GymProfileResponse requestInfo(Long profileId, String note, String actorUsername);

    /** UC-014: đình chỉ Gym vi phạm chính sách — chỉ khi APPROVED -> SUSPENDED + ẩn khỏi marketplace. */
    GymProfileResponse suspend(Long profileId, String reason, String actorUsername);

    /** UC-014: kích hoạt lại Gym bị đình chỉ — chỉ khi SUSPENDED -> APPROVED + hiển thị lại. */
    GymProfileResponse reactivate(Long profileId, String actorUsername);

    /**
     * Bug S2-01: địa chỉ không đúng chuẩn -> yêu cầu Gym xác minh lại. Không đổi
     * verificationStatus (gym vẫn nhận booking), chỉ gắn cờ + gửi thông báo kèm lý do.
     */
    GymProfileResponse requestAddressRecheck(Long profileId, String note, String actorUsername);
}
