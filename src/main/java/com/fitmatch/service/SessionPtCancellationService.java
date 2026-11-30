package com.fitmatch.service;

import com.fitmatch.dto.ticket.SessionPtCancellationDto;
import com.fitmatch.common.response.PageResponse;
import com.fitmatch.entity.PtLeaveRequest;
import com.fitmatch.entity.TrainingSession;
import org.springframework.data.domain.Pageable;

import java.util.List;

/** PT hủy ca, khách đặt bù và vận hành xem xét gia hạn. Giữ hỗ trợ dữ liệu hoàn phụ phí cũ. */
public interface SessionPtCancellationService {

    /** Các quyết định còn treo của khách đang đăng nhập. */
    List<SessionPtCancellationDto> myPending(String customerUsername);

    SessionPtCancellationDto cancelByPt(String ptUsername, Long sessionId,
            com.fitmatch.dto.ticket.PtSessionCancellationRequest request);

    void restoreForLeave(PtLeaveRequest leave, TrainingSession session);

    PageResponse<SessionPtCancellationDto> gymHistory(String gymUsername, Pageable pageable);

    SessionPtCancellationDto requestExtension(String username, Long sessionId, String reason);

    PageResponse<SessionPtCancellationDto> extensionRequests(Pageable pageable);

    SessionPtCancellationDto decideExtension(Long id, boolean approved, int days, String note, String actor);

    /**
     * Khách chọn nhận hoàn tiền thay vì đổi PT. Hoàn đúng phụ phí PT của MỘT
     * ngày, đã chiết theo tỉ lệ voucher/điểm đã dùng.
     */
    SessionPtCancellationDto refund(String customerUsername, Long sessionId);

    /**
     * Khách đã chọn PT thay thế — đóng quyết định treo. Gọi từ
     * {@code TicketSchedulingService.setPt}, không phơi ra thành endpoint riêng.
     */
    void markReplaced(Long sessionId);

    /**
     * Chốt tự động cho buổi tới ngày mà khách vẫn chưa quyết: hoàn tiền. Khách
     * không được thiệt chỉ vì quên thao tác.
     *
     * @return số quyết định đã chốt
     */
    int autoResolveDueCancellations();
}
