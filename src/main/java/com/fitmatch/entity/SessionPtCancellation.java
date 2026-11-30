package com.fitmatch.entity;

import com.fitmatch.common.enums.PtCancellationStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

/** Lưu ca bị PT hủy, lý do, trách nhiệm và quá trình đặt bù hoặc gia hạn. */
@Entity
@Table(name = "session_pt_cancellations", indexes = {
        @Index(name = "idx_session_ptcancel_session", columnList = "training_session_id,status"),
        @Index(name = "idx_session_ptcancel_pending", columnList = "status,created_at")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SessionPtCancellation extends BaseEntity {

    @jakarta.persistence.Version
    private long version;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "training_session_id", nullable = false)
    private TrainingSession trainingSession;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "leave_request_id")
    private PtLeaveRequest leaveRequest;

    /**
     * Snapshot PT đã bị gỡ. Buổi tập đã xoá {@code pt_profile_id} nên không
     * chép lại thì màn hình của khách không nói được "PT nào nghỉ".
     */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "former_pt_profile_id", nullable = false)
    private PtProfile formerPtProfile;

    @Column(name = "former_slot_start", nullable = false)
    private LocalTime formerSlotStart;

    @Column(name = "former_slot_end")
    private LocalTime formerSlotEnd;

    @Column(name = "former_session_date")
    private LocalDate formerSessionDate;

    @Column(name = "cancellation_reason", length = 1000)
    private String cancellationReason;

    @Column(name = "late_cancellation")
    private Boolean lateCancellation;

    @Column(name = "proposed_date")
    private LocalDate proposedDate;

    @Column(name = "proposed_slot_start")
    private LocalTime proposedSlotStart;

    @Column(name = "extension_status", length = 20)
    private String extensionStatus;

    @Column(name = "extension_reason", length = 1000)
    private String extensionReason;

    @Column(name = "extension_requested_at")
    private LocalDateTime extensionRequestedAt;

    @Column(name = "extension_days")
    private Integer extensionDays;

    @Column(name = "extension_decision", length = 1000)
    private String extensionDecision;

    @Column(name = "extension_reviewed_by", length = 255)
    private String extensionReviewedBy;

    @Column(name = "extension_reviewed_at")
    private LocalDateTime extensionReviewedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private PtCancellationStatus status = PtCancellationStatus.PENDING_CUSTOMER;

    /** Số tiền đã hoàn về ví khách; null khi khách chọn PT thay thế. */
    @Column(name = "refund_amount", precision = 12, scale = 2)
    private BigDecimal refundAmount;

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;
}
