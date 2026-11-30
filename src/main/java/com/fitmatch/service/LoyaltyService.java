package com.fitmatch.service;

import com.fitmatch.dto.loyalty.LoyaltyBalanceResponse;
import com.fitmatch.entity.Ticket;
import org.springframework.data.domain.Pageable;

/**
 * Điểm thưởng (UC-073). Câu 35: TÍCH điểm khi thanh toán vé thành công (mô hình
 * cũ tích khi hoàn tất buổi tập). Câu 14: TIÊU điểm là dùng toàn bộ số khả
 * dụng, cap ở số tiền phải trả — không còn ô nhập số điểm.
 * Tỷ lệ quy đổi cố định ở LoyaltyServiceImpl.
 */
public interface LoyaltyService {

    LoyaltyBalanceResponse balance(String username, Pageable pageable);

    /** Số điểm khả dụng của khách — dùng cho toggle "dùng toàn bộ điểm". */
    int availablePoints(String username);

    /** Trừ điểm thật khi mua vé (khoá tài khoản + kiểm tra số dư). */
    void consumeForTicket(Ticket ticket);

    /** Câu 35: tích điểm khi thanh toán vé thành công. Không ném lỗi vào luồng chính. */
    void earnFromTicket(Ticket ticket);

    /**
     * Hoàn lại điểm đã dùng khi vé bị hủy hoặc hoàn toàn bộ. Caller giữ khóa vé
     * và bảo đảm mỗi vé chỉ được hoàn một lần.
     */
    void refundToTicket(Ticket ticket);

    void reconcileEarnedPoints(com.fitmatch.entity.Ticket ticket, java.math.BigDecimal remainingBasePaid);

    /** Hoàn điểm đã dùng theo phần ngày chưa sử dụng của vé. */
    void refundUnusedTicketPoints(Ticket ticket, int usedDays);
}
