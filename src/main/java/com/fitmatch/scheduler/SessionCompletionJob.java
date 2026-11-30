package com.fitmatch.scheduler;

import com.fitmatch.service.TicketMaintenanceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Câu 9: buổi tập tiêu theo NGÀY, không theo điểm danh. Ngày đã trôi qua thì
 * buổi chuyển DONE bất kể khách có mặt hay không — đây là lý do
 * BookingAutoNoShowJob biến mất hoàn toàn ở mô hình vé.
 *
 * <p>Chạy sau nửa đêm và khi khởi động lại để xử lý ngày đã kết thúc
 * nếu ứng dụng bỏ lỡ lượt trước.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SessionCompletionJob {

    private final TicketMaintenanceService maintenanceService;
    private final GroupClassStartJob groupClassStartJob;

    @Scheduled(cron = "${app.ticket.session-completion-cron:0 10 0 * * *}")
    @EventListener(ApplicationReadyEvent.class)
    public void completeElapsedSessions() {
        // Quyết định §4.1: chốt các buổi mất PT mà khách chưa quyết TRƯỚC khi
        // đẩy buổi sang DONE. Ngược thứ tự thì buổi đóng lại trong khi vẫn còn
        // một khoản phụ phí PT treo chưa hoàn cho khách.
        try {
            maintenanceService.autoResolvePtCancellations();
        } catch (Exception e) {
            log.error("PT cancellation auto-resolve failed", e);
        }
        try {
            groupClassStartJob.evaluateDueClasses();
            maintenanceService.completeElapsedSessions();
        } catch (Exception e) {
            log.error("Session completion job failed", e);
        }
    }
}
