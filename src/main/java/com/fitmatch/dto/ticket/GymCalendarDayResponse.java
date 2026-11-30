package com.fitmatch.dto.ticket;

import com.fitmatch.common.enums.TicketKind;
import com.fitmatch.entity.TrainingSession;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

/**
 * Lịch quản lý của gym, ĐÃ GOM THEO NGÀY ở server. Đây là điểm sửa của bẫy cũ:
 * FE không còn tải 200 bản ghi rồi tự gom ở client, mà hỏi đúng khoảng ngày
 * đang xem.
 *
 * <p>Read-only hoàn toàn — gym không duyệt, không từ chối, không đổi lịch
 * (quyết định #7). Thao tác duy nhất là xác nhận buổi có PT kèm ảnh.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GymCalendarDayResponse {

    private LocalDate date;
    private List<Entry> sessions;

    @Getter
    @Setter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Entry {
        private Long sessionId;
        private Long ticketId;
        private String customerName;
        private TicketKind ticketKind;
        private String ticketName;
        /** Vé gói hiện "ngày 3/10"; vé ngày thì cả hai đều = 1. */
        private Integer dayIndex;
        private Integer dayCount;
        private String ptName;
        private LocalTime slotStart;
        private LocalTime slotEnd;
        private boolean checkedIn;
        private LocalDateTime checkedInAt;
        private LocalDateTime checkedOutAt;
        private String checkedOutBy;
        private boolean ptConfirmed;
        private boolean ptConfirmationAvailable;
        private com.fitmatch.common.enums.AttendanceStatus ptAttendanceStatus;
        private LocalDateTime gymAcknowledgedAt;
        private LocalDate sessionDate;
        private Integer minutesPerDay;
        private com.fitmatch.common.enums.SessionStatus status;
        private String gymCancellationReason;
        private com.fitmatch.common.enums.AttendanceStatus attendanceStatus;
        private String attendanceReason;
        private String customerNote;
        private String ptNote;

        public static Entry of(TrainingSession s) {
            return Entry.builder()
                    .sessionId(s.getId())
                    .ticketId(s.getTicket().getId())
                    .customerName(s.getTicket().getCustomer().getFullName())
                    .ticketKind(s.getTicket().getKind())
                    .ticketName(s.getTicket().getTicketType().getName())
                    .dayIndex(s.getDayIndex())
                    .dayCount(s.getTicket().getDayCount())
                    .ptName(s.getPtProfile() != null ? s.getPtProfile().getDisplayName() : null)
                    .slotStart(s.getPtSlotStart())
                    .slotEnd(s.getPtSlotEnd())
                    .checkedIn(s.getCheckedInAt() != null)
                    .checkedInAt(s.getCheckedInAt())
                    .checkedOutAt(s.getCheckedOutAt())
                    .checkedOutBy(s.getCheckedOutBy())
                    .ptConfirmed(s.getPtConfirmedAt() != null)
                    .ptConfirmationAvailable(s.canConfirmPtAttendance(LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh"))))
                    .ptAttendanceStatus(s.getPtAttendanceStatus())
                    .gymAcknowledgedAt(s.getGymAcknowledgedAt())
                    .sessionDate(s.getSessionDate())
                    .minutesPerDay(s.requiredPtMinutes())
                    .status(s.getStatus())
                    .gymCancellationReason(s.getStatus() == com.fitmatch.common.enums.SessionStatus.CANCELLED_BY_GYM
                            ? s.getStatusReason() : null)
                    .attendanceStatus(s.getAttendanceStatus())
                    .attendanceReason(s.getAttendanceReason())
                    .customerNote(s.getCustomerNote())
                    .ptNote(s.getPtNote())
                    .build();
        }
    }
}
