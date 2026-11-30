package com.fitmatch.entity;

import com.fitmatch.common.enums.PtAddonStatus;
import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.*;

@Entity
@Table(name = "session_pt_addons")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class SessionPtAddon extends BaseEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "session_id", nullable = false)
    private TrainingSession session;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "pt_profile_id", nullable = false)
    private PtProfile ptProfile;
    @Column(name = "session_date", nullable = false) private LocalDate sessionDate;
    @Column(name = "slot_start", nullable = false) private LocalTime slotStart;
    @Column(name = "slot_end", nullable = false) private LocalTime slotEnd;
    @Column(name = "extra_hours", nullable = false) private int extraHours;
    @Column(name = "extra_blocks", nullable = false) private int extraBlocks;
    @Column(nullable = false, precision = 14, scale = 2) private BigDecimal amount;
    @Column(name = "refunded_amount", nullable = false, precision = 14, scale = 2)
    @Builder.Default private BigDecimal refundedAmount = BigDecimal.ZERO;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 30) private PtAddonStatus status;
    @Column(name = "hold_expires_at", nullable = false) private LocalDateTime holdExpiresAt;
    @Column(name = "idempotency_key", nullable = false, length = 80) private String idempotencyKey;
    @Version @Builder.Default private long version = 0;
}
