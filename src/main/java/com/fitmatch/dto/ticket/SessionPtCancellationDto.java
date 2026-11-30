package com.fitmatch.dto.ticket;

import com.fitmatch.common.enums.PtCancellationStatus;
import com.fitmatch.entity.SessionPtCancellation;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

/** Lượt PT được trả lại cùng ca gốc, đề xuất thay thế và kết quả xem xét gia hạn. */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SessionPtCancellationDto {

    private Long id;
    private Long sessionId;
    private Long ticketId;
    private Long branchId;
    private Integer minutesPerDay;
    private LocalDateTime ticketExpiresAt;
    private LocalDate sessionDate;

    private Long formerPtProfileId;
    private String formerPtName;
    private LocalTime formerSlotStart;
    private LocalTime formerSlotEnd;

    private PtCancellationStatus status;

    /** Số tiền sẽ hoàn nếu khách chọn hoàn — null/0 nghĩa là chỉ còn đường đổi PT. */
    private BigDecimal estimatedRefund;

    /** Số tiền đã hoàn thật; chỉ có giá trị khi status = REFUNDED. */
    private BigDecimal refundAmount;

    private LocalDateTime resolvedAt;
    private LocalDateTime cancelledAt;
    private String reason;
    private Boolean lateCancellation;
    private LocalDate proposedDate;
    private LocalTime proposedSlotStart;
    private String extensionStatus;
    private String extensionReason;
    private Integer extensionDays;
    private String extensionDecision;
    private String extensionReviewedBy;
    private LocalDateTime extensionReviewedAt;
    private String responsibleParty;
    private String customerName;

    public static SessionPtCancellationDto of(SessionPtCancellation c, BigDecimal estimatedRefund) {
        return SessionPtCancellationDto.builder()
                .id(c.getId())
                .sessionId(c.getTrainingSession() != null ? c.getTrainingSession().getId() : null)
                .ticketId(c.getTrainingSession().getTicket().getId())
                .branchId(c.getTrainingSession().getGymBranch().getId())
                .minutesPerDay(c.getTrainingSession().requiredPtMinutes())
                .ticketExpiresAt(c.getTrainingSession().getTicket().getExpiresAt())
                .sessionDate(c.getFormerSessionDate() != null
                        ? c.getFormerSessionDate() : c.getTrainingSession().getSessionDate())
                .formerPtProfileId(c.getFormerPtProfile() != null
                        ? c.getFormerPtProfile().getId() : null)
                .formerPtName(c.getFormerPtProfile() != null
                        ? c.getFormerPtProfile().getDisplayName() : null)
                .formerSlotStart(c.getFormerSlotStart())
                .formerSlotEnd(c.getFormerSlotEnd())
                .status(c.getStatus())
                .estimatedRefund(estimatedRefund)
                .refundAmount(c.getRefundAmount())
                .resolvedAt(c.getResolvedAt())
                .cancelledAt(c.getCreatedAt())
                .reason(c.getCancellationReason())
                .lateCancellation(c.getLateCancellation())
                .proposedDate(c.getProposedDate())
                .proposedSlotStart(c.getProposedSlotStart())
                .extensionStatus(c.getExtensionStatus())
                .extensionReason(c.getExtensionReason())
                .extensionDays(c.getExtensionDays())
                .extensionDecision(c.getExtensionDecision())
                .extensionReviewedBy(c.getExtensionReviewedBy())
                .extensionReviewedAt(c.getExtensionReviewedAt())
                .responsibleParty("PT")
                .customerName(c.getTrainingSession().getTicket().getCustomer().getFullName())
                .build();
    }
}
