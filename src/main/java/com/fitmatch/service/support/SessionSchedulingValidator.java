package com.fitmatch.service.support;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.common.enums.TicketKind;
import com.fitmatch.common.enums.TicketStatus;
import com.fitmatch.common.enums.VerificationStatus;
import com.fitmatch.entity.OperatingHour;
import com.fitmatch.entity.Ticket;
import com.fitmatch.entity.TrainingSession;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.repository.OperatingHourRepository;
import com.fitmatch.repository.TrainingSessionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Điều kiện đặt lịch ở cấp VÉ — nửa thứ nhất của {@code BookingEligibilityChecker}
 * cũ. Cố ý không biết gì về PT: buổi tập không có PT chỉ đi qua lớp này và
 * không bao giờ chạm {@link PtSlotValidator}.
 *
 * <p>Những thứ đã biến mất so với mô hình cũ: sức chứa, thời gian báo trước tối
 * thiểu, và ràng buộc "một khách một khung giờ". Vé có giá trị cả ngày nên trùng
 * ngày là chuyện bình thường — khách chỉ được CẢNH BÁO ở tầng API (câu 29),
 * không bị chặn.
 *
 * <p>Giờ mở cửa chi nhánh quay lại nhưng CHỈ cho đúng một câu hỏi: đặt lịch cho
 * CHÍNH HÔM NAY khi chi nhánh đã đóng cửa. Đặt cho ngày mai trở đi không cần
 * biết giờ giấc — gym còn cả ngày để mở cửa. Không tái lập ràng buộc "buổi tập
 * phải nằm trong giờ mở cửa": vé tính theo NGÀY, không theo khung giờ.
 *
 * <p>Đổi lịch cần báo trước ít nhất 12 giờ, tính từ giờ bắt đầu buổi gốc.
 */
@Component
@RequiredArgsConstructor
public class SessionSchedulingValidator {

    public static final ZoneId SCHEDULING_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final int RESCHEDULE_NOTICE_HOURS = 12;

    /**
     * Buổi còn chiếm một ngày của vé. Chỉ {@code CANCELLED} (huỷ kéo theo khi
     * hoàn cả vé) mới trả lại ngày; ngày khách TỰ huỷ thì không, vì khách đã
     * nhận tiền hoàn của đúng ngày đó (V94).
     */
    public static final Set<SessionStatus> CONSUMING_STATUSES =
            Set.of(SessionStatus.SCHEDULED, SessionStatus.DONE,
                    SessionStatus.CANCELLED_BY_CUSTOMER);

    private final TrainingSessionRepository trainingSessionRepository;
    private final OperatingHourRepository operatingHourRepository;

    /**
     * Kiểm tra vé còn đặt lịch được và các ngày yêu cầu hợp lệ.
     *
     * @param dates các ngày định đặt trong một lần gọi (vé DAY: 1 ngày; vé
     *              PACKAGE: đủ {@code dayCount} ngày liên tiếp)
     */
    public void assertSchedulable(Ticket ticket, List<LocalDate> dates) {
        assertSchedulable(ticket, dates, LocalDateTime.now());
    }

    /**
     * Bản nhận ngày tường minh — giữ cho các test cũ không phụ thuộc đồng hồ máy.
     * Quy về ĐẦU ngày: chỉ hỏi "ngày nào", nên mọi giờ đóng cửa đều còn ở phía
     * trước và luật giờ đóng cửa không đổi kết quả.
     */
    public void assertSchedulable(Ticket ticket, List<LocalDate> dates, LocalDate today) {
        assertSchedulable(ticket, dates, today.atStartOfDay());
    }

    /** Bản đầy đủ: cần cả GIỜ vì đặt cho hôm nay phải trước giờ đóng cửa. */
    public void assertSchedulable(Ticket ticket, List<LocalDate> dates, LocalDateTime now) {
        LocalDate today = now.toLocalDate();
        List<String> reasons = new ArrayList<>(ticketIssues(ticket, now));

        if (dates == null || dates.isEmpty()) {
            reasons.add("Vui lòng chọn ít nhất một ngày tập");
        } else {
            if (new HashSet<>(dates).size() != dates.size()) {
                reasons.add("Danh sách ngày tập bị trùng");
            }
            for (LocalDate date : dates) {
                if (date.isBefore(today)) {
                    reasons.add("Không thể đặt lịch cho ngày đã qua: " + date);
                }
                if (ticket.getExpiresAt() != null && date.isAfter(ticket.getExpiresAt().toLocalDate())) {
                    reasons.add("Ngày " + date + " vượt quá hạn dùng của vé ("
                            + ticket.getExpiresAt().toLocalDate() + ")");
                }
                closedTodayIssue(ticket, date, now).ifPresent(reasons::add);
            }

            long alreadyBooked = trainingSessionRepository
                    .countByTicket_IdAndStatusNot(ticket.getId(), SessionStatus.CANCELLED);
            if (alreadyBooked + dates.size() > ticket.getDayCount()) {
                reasons.add("Vé chỉ còn " + Math.max(0, ticket.getDayCount() - alreadyBooked)
                        + " ngày chưa đặt (yêu cầu " + dates.size() + " ngày)");
            }
            // Vé gói phải đặt trọn gói một lần: n ngày liên tiếp từ ngày bắt đầu.
            // Đặt lẻ từng ngày sẽ phá luôn ý nghĩa của "gói liên tiếp" ở câu 27.
            if (ticket.getKind() == TicketKind.PACKAGE
                    && (alreadyBooked > 0 || dates.size() != ticket.getDayCount())) {
                reasons.add("Vé gói phải đặt trọn " + ticket.getDayCount() + " ngày trong một lần");
            }
        }

        reject(reasons);
    }

    /**
     * Dời MỘT ngày tập sang ngày khác.
     *
     * <p>Ai được đổi NGÀY (sheet 7 mục 2):
     *
     * <ul>
     *   <li><b>Vé DAY</b> — đổi sang ngày khác thoải mái. Vé một ngày thì "ngày
     *       nào" chính là toàn bộ nội dung của nó.</li>
     *   <li><b>Vé nhiều ngày / vé tháng</b> — CHỈ đổi khung giờ trong chính ngày
     *       đó, không đổi được sang ngày khác. Đổi khung giờ đi đường khác
     *       ({@code PUT /api/sessions/&#123;id&#125;/pt}) nên không chạm vào đây.</li>
     * </ul>
     *
     * <p>V94 từng nới cho vé gói đổi ngày tự do, và kết quả đúng như luật liên
     * tiếp (câu 27) đã cảnh báo: một gói 10 ngày bị rải thành 11/9, 26/9, 3/10,
     * 8/10… — không còn là "gói n ngày liên tiếp" theo bất kỳ nghĩa nào, và gym
     * mất khả năng dự báo tải. Nay khoá lại đúng phạm vi: cấm đổi NGÀY, không
     * cấm đổi giờ.
     *
     * <p>Chỉ chặn khi ngày THẬT SỰ đổi — gọi với đúng ngày cũ là thao tác rỗng,
     * ném lỗi ở đó chỉ làm caller phải tự đi kiểm trước khi gọi.
     *
     * <p>Cái luôn giữ: hạn 00:00 ngày tập, hạn dùng vé, và ngày mới không được
     * trùng một ngày khác của CHÍNH vé đó (hai ngày một vé trong một ngày là vô
     * nghĩa — vé vốn có giá trị cả ngày).
     */
    public void assertReschedulable(Ticket ticket, TrainingSession session, LocalDate newDate) {
        assertReschedulable(ticket, session, newDate, LocalDateTime.now(SCHEDULING_ZONE));
    }

    /** Xem {@link #assertSchedulable(Ticket, List, LocalDate)} về việc quy đầu ngày. */
    public void assertReschedulable(Ticket ticket, TrainingSession session,
                                    LocalDate newDate, LocalDate today) {
        assertReschedulable(ticket, session, newDate, today.atStartOfDay());
    }

    /** Dời sang HÔM NAY cũng phải trước giờ đóng cửa — cùng luật với đặt mới. */
    public void assertReschedulable(Ticket ticket, TrainingSession session,
                                    LocalDate newDate, LocalDateTime now) {
        assertReschedulable(ticket, session, newDate, now, session.getGymBranch());
    }

    public void assertReschedulable(Ticket ticket, TrainingSession session, LocalDate newDate,
                                    LocalDateTime now, com.fitmatch.entity.GymBranch branch) {
        if (branch == null) {
            branch = ticket.getGymBranch();
        }
        LocalDate today = now.toLocalDate();
        List<String> reasons = new ArrayList<>(ticketIssues(ticket, now));

        if (ticket.getKind() == TicketKind.PACKAGE && !newDate.equals(session.getSessionDate())) {
            reasons.add("Vé nhiều ngày chỉ đổi được khung giờ trong ngày "
                    + session.getSessionDate() + ", không dời sang ngày khác được");
        }
        if (trainingSessionRepository.existsByTicket_IdAndSessionDateAndStatusNotAndIdNot(
                ticket.getId(), newDate, SessionStatus.CANCELLED, session.getId())) {
            reasons.add("Vé này đã có một ngày tập vào " + newDate);
        }
        if (session.getStatus() != SessionStatus.SCHEDULED) {
            reasons.add("Buổi tập không còn ở trạng thái đặt trước (hiện: " + session.getStatus() + ")");
        }
        if (session.getCheckedInAt() != null || session.getCheckedOutAt() != null) {
            reasons.add("Buổi tập đã điểm danh, không thể dời lịch");
        }
        var settlement = ticket.getSettlementStatus();
        if (settlement != com.fitmatch.common.enums.SettlementStatus.HELD
                && settlement != com.fitmatch.common.enums.SettlementStatus.NONE) {
            reasons.add("Vé đang được xử lý thanh toán, không thể dời lịch");
        }
        if (hasMissedRescheduleDeadline(session, now)) {
            reasons.add("Đã quá hạn đổi lịch. Cần dời lịch trước giờ bắt đầu buổi tập ít nhất 12 giờ");
        }
        if (newDate.isBefore(today)) {
            reasons.add("Không thể dời sang ngày đã qua: " + newDate);
        }
        if (ticket.getExpiresAt() != null && newDate.isAfter(ticket.getExpiresAt().toLocalDate())) {
            reasons.add("Ngày " + newDate + " vượt quá hạn dùng của vé ("
                    + ticket.getExpiresAt().toLocalDate() + ")");
        }
        closedTodayIssue(branch, newDate, now).ifPresent(reasons::add);
        if (branch != null && session.getGymBranch() != null
                && !branch.getId().equals(session.getGymBranch().getId()) && !newDate.equals(today)) {
            var hours = operatingHourRepository.findByGymBranch_IdOrderByDayOfWeek(branch.getId());
            if (!hours.isEmpty() && hours.stream().noneMatch(hour ->
                    Objects.equals(hour.getDayOfWeek(), newDate.getDayOfWeek().getValue()) && !hour.isClosed())) {
                reasons.add("Chi nhánh nghỉ vào ngày đã chọn");
            }
        }

        reject(reasons);
    }

    public static boolean hasMissedRescheduleDeadline(TrainingSession session, LocalDateTime now) {
        LocalTime start = session.getPtSlotStart();
        LocalDateTime originalStart = LocalDateTime.of(
                session.getSessionDate(), start == null ? LocalTime.MIDNIGHT : start);
        return now.isAfter(originalStart.minusHours(RESCHEDULE_NOTICE_HOURS));
    }

    /**
     * Chi nhánh đã đóng cửa cho ngày HÔM NAY chưa. Trả rỗng với mọi ngày khác:
     * ngày mai trở đi thì giờ giấc hôm nay không nói lên điều gì.
     *
     * <p>Chi nhánh CHƯA khai giờ hoạt động thì bỏ qua luật này. Không có dữ liệu
     * khác với "đóng cửa" — suy diễn ngược lại sẽ khoá đặt lịch trong ngày của
     * mọi chi nhánh chưa kịp cấu hình, một lỗi im lặng không ai truy ra được.
     * Đã khai mà thiếu đúng thứ trong tuần đó thì mới là nghỉ.
     */
    private Optional<String> closedTodayIssue(Ticket ticket, LocalDate date, LocalDateTime now) {
        return closedTodayIssue(ticket.getGymBranch(), date, now);
    }

    private Optional<String> closedTodayIssue(com.fitmatch.entity.GymBranch branch, LocalDate date, LocalDateTime now) {
        if (!date.equals(now.toLocalDate()) || branch == null) {
            return Optional.empty();
        }
        List<OperatingHour> hours = operatingHourRepository
                .findByGymBranch_IdOrderByDayOfWeek(branch.getId());
        if (hours.isEmpty()) {
            return Optional.empty();
        }
        Optional<OperatingHour> forToday = hours.stream()
                .filter(h -> Objects.equals(h.getDayOfWeek(), date.getDayOfWeek().getValue()))
                .findFirst();
        if (forToday.isEmpty() || forToday.get().isClosed()) {
            return Optional.of("Chi nhánh nghỉ hôm nay — vui lòng chọn ngày khác");
        }
        LocalTime closeTime = forToday.get().getCloseTime();
        if (closeTime != null && !now.toLocalTime().isBefore(closeTime)) {
            return Optional.of("Chi nhánh đã đóng cửa hôm nay (đóng lúc " + closeTime
                    + ") — vui lòng chọn ngày khác");
        }
        return Optional.empty();
    }

    public void assertReplacementDate(Ticket ticket, LocalDate date, LocalDateTime now) {
        List<String> reasons = new ArrayList<>(ticketIssues(ticket, now));
        if (date.isBefore(now.toLocalDate())
                || (ticket.getExpiresAt() != null && date.isAfter(ticket.getExpiresAt().toLocalDate()))) {
            reasons.add("Chọn ngày đặt bù trong hạn sử dụng vé");
        }
        closedTodayIssue(ticket, date, now).ifPresent(reasons::add);
        reject(reasons);
    }

    /** Điều kiện chung: vé dùng được và phòng gym còn nhận khách. */
    private List<String> ticketIssues(Ticket ticket, LocalDateTime now) {
        List<String> reasons = new ArrayList<>();
        if (ticket.getStatus() != TicketStatus.ACTIVE) {
            reasons.add("Vé không ở trạng thái sử dụng được (hiện: " + ticket.getStatus() + ")");
        }
        if (ticket.getExpiresAt() != null && ticket.getExpiresAt().isBefore(now)) {
            reasons.add("Vé đã hết hạn ngày " + ticket.getExpiresAt().toLocalDate());
        }
        if (ticket.getGymProfile().getVerificationStatus() != VerificationStatus.APPROVED
                || !ticket.getGymProfile().isActive()) {
            reasons.add("Phòng gym hiện không nhận đặt lịch");
        }
        return reasons;
    }

    private void reject(List<String> reasons) {
        if (!reasons.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "Không thể đặt lịch: " + String.join("; ", reasons));
        }
    }
}
