package com.fitmatch.dto.ticket;

import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.entity.TrainingSession;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TrainingSessionResponse {

    private Long id;
    private Long ticketId;
    private Long gymBranchId;
    private Long groupClassId;
    private String groupClassName;
    private String gymBranchName;
    private Integer dayIndex;
    private LocalDate sessionDate;
    private SessionStatus status;
    private String gymCancellationReason;

    private Long ptProfileId;
    private boolean ptAddonPaid;
    private String ptName;
    private LocalTime ptSlotStart;
    private LocalTime ptSlotEnd;
    private Integer paidPtDurationMinutes;

    /** Chỉ có nghĩa với buổi có PT — buổi tự tập không có check-in. */
    private LocalDateTime checkedInAt;
    private LocalDateTime checkedOutAt;
    private String checkedOutBy;
    private LocalDateTime ptAcknowledgedAt;
    private LocalDateTime gymAcknowledgedAt;

    private LocalDateTime ptConfirmedAt;
    private com.fitmatch.common.enums.AttendanceStatus ptAttendanceStatus;
    private String evidenceUrl;
    private com.fitmatch.common.enums.AttendanceStatus attendanceStatus;
    private LocalDateTime attendanceRecordedAt;
    private String attendanceRecordedBy;
    private String attendanceReason;
    private String customerNote;
    private String ptNote;

    /**
     * V94: số tiền đã hoàn khi khách huỷ đúng buổi này. Null = chưa huỷ; 0 =
     * huỷ quá muộn nên không được hoàn — lịch phải nói ra con số đó, nếu không
     * khách chỉ thấy một ngày biến mất mà không biết mình được lại bao nhiêu.
     */
    private java.math.BigDecimal cancelRefundAmount;

    /**
     * Chỉ điền ở lịch dạy của PT ({@link #forPt}). Buổi tập vốn chỉ mang
     * {@code ticketId}, mà PT nhìn "vé #123" thì không biết mình dạy ai; còn ở
     * lịch của chính khách thì tên đó là tên họ, thêm vào chỉ tốn chỗ.
     */
    private String customerName;

    public static TrainingSessionResponse of(TrainingSession s) {
        return TrainingSessionResponse.builder()
                .id(s.getId())
                .ticketId(s.getTicket().getId())
                .groupClassId(s.getGroupClass() == null ? null : s.getGroupClass().getId())
                .groupClassName(s.getGroupClass() == null ? null : s.getGroupClass().getClassName())
                .gymBranchId(s.getGymBranch() == null ? null : s.getGymBranch().getId())
                .gymBranchName(s.getGymBranch() == null ? null : s.getGymBranch().getName())
                .dayIndex(s.getDayIndex())
                .sessionDate(s.getSessionDate())
                .status(s.getStatus())
                .gymCancellationReason(s.getStatus() == SessionStatus.CANCELLED_BY_GYM ? s.getStatusReason() : null)
                .ptProfileId(s.getPtProfile() != null ? s.getPtProfile().getId() : null)
                .ptAddonPaid(s.isPtAddonPaid())
                .ptName(s.getPtProfile() != null ? s.getPtProfile().getDisplayName() : null)
                .ptSlotStart(s.getPtSlotStart())
                .ptSlotEnd(s.getPtSlotEnd())
                .paidPtDurationMinutes(s.getPaidPtDurationMinutes())
                .checkedInAt(s.getCheckedInAt())
                .checkedOutAt(s.getCheckedOutAt())
                .checkedOutBy(s.getCheckedOutBy())
                .ptAcknowledgedAt(s.getPtAcknowledgedAt())
                .gymAcknowledgedAt(s.getGymAcknowledgedAt())
                .ptConfirmedAt(s.getPtConfirmedAt())
                .ptAttendanceStatus(s.getPtAttendanceStatus())
                .evidenceUrl(s.getEvidenceUrl())
                .attendanceStatus(s.getAttendanceStatus())
                .attendanceRecordedAt(s.getAttendanceRecordedAt())
                .attendanceRecordedBy(s.getAttendanceRecordedBy())
                .attendanceReason(s.getAttendanceReason())
                .customerNote(s.getCustomerNote())
                .ptNote(s.getPtNote())
                .cancelRefundAmount(s.getCancelRefundAmount())
                .build();
    }

    /** Bản cho lịch dạy của PT — kèm tên khách của vé. */
    public static TrainingSessionResponse forPt(TrainingSession s) {
        TrainingSessionResponse response = of(s);
        var customer = s.getTicket() != null ? s.getTicket().getCustomer() : null;
        if (customer != null) {
            response.setCustomerName(customer.getFullName());
        }
        return response;
    }
}
