package com.fitmatch.service.impl;

import com.fitmatch.common.enums.PtStatus;
import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.common.enums.TicketStatus;
import com.fitmatch.entity.PtProfile;
import com.fitmatch.entity.Ticket;
import com.fitmatch.entity.TrainingSession;
import com.fitmatch.repository.PtShiftAssignmentRepository;
import com.fitmatch.repository.PtProfileRepository;
import com.fitmatch.repository.TicketRepository;
import com.fitmatch.repository.TrainingSessionRepository;
import com.fitmatch.service.SessionPtCancellationService;
import com.fitmatch.service.SettlementService;
import com.fitmatch.service.TicketMaintenanceService;
import com.fitmatch.service.support.NotificationDispatcher;
import com.fitmatch.service.support.SessionLifecycle;
import com.fitmatch.service.support.TicketLifecycle;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class TicketMaintenanceServiceImpl implements TicketMaintenanceService {

    /** Nhắc trước khi vé hết hạn. */
    private static final int EXPIRY_WARNING_DAYS = 3;

    /**
     * Cửa sổ kiểm "PT đã được xếp ca chưa". Hai tuần đủ để Gym kịp xử lý mà
     * không cảnh báo quá sớm — lịch tháng sau thường chưa xếp là bình thường.
     */
    private static final int ROSTER_HORIZON_DAYS = 14;

    private final TicketRepository ticketRepository;
    private final TrainingSessionRepository sessionRepository;
    private final PtProfileRepository ptProfileRepository;
    private final PtShiftAssignmentRepository shiftAssignmentRepository;
    private final TicketLifecycle ticketLifecycle;
    private final SessionLifecycle sessionLifecycle;
    private final SettlementService settlementService;
    private final SessionPtCancellationService sessionPtCancellationService;
    private final NotificationDispatcher notificationDispatcher;
    private final com.fitmatch.repository.SessionPtCancellationRepository cancellationRepository;
    private final com.fitmatch.service.SessionPtAddonService addonService;

    @Override
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public int completeElapsedSessions() {
        List<TrainingSession> elapsed = sessionRepository
                .findByStatusAndSessionDateBefore(SessionStatus.SCHEDULED, LocalDate.now(com.fitmatch.service.support.SessionSchedulingValidator.SCHEDULING_ZONE));
        if (elapsed.isEmpty()) {
            return 0;
        }
        // Gom vé lại: một vé gói 10 ngày sẽ có nhiều buổi cùng hoàn tất trong một
        // lượt chạy, không được kiểm tra USED_UP mười lần.
        Set<Ticket> touched = new LinkedHashSet<>();
        int completed = 0;
        for (TrainingSession session : elapsed) {
            if (session.getTicket() != null) addonService.lockForMutation(session);
            if (session.getStatus() != SessionStatus.SCHEDULED
                    || cannotSettle(session.getTicket()) || groupCannotSettle(session.getGroupClass())) {
                continue;
            }
            completed++;
            boolean recordedAttendance = session.getPtProfile() != null && session.getAttendanceStatus()
                    == com.fitmatch.common.enums.AttendanceStatus.UNRECORDED;
            if (recordedAttendance) {
                session.setAttendanceStatus(session.getCheckedInAt() == null
                        ? com.fitmatch.common.enums.AttendanceStatus.ABSENT
                        : com.fitmatch.common.enums.AttendanceStatus.PRESENT);
                session.setAttendanceRecordedAt(java.time.LocalDateTime.now());
                session.setAttendanceRecordedBy("system");
                session.setAttendanceReason("Attendance recorded when the training day ended");
            }
            sessionLifecycle.transition(session, SessionStatus.DONE, "Ngày tập đã trôi qua");
            sessionRepository.save(session);
            if (recordedAttendance) {
                notificationDispatcher.sessionAttendanceRecorded(session, false);
            }
            // Câu 36: buổi xong là mốc mở đánh giá HLV. Mời ngay tại đây, cùng lúc
            // với lần chuyển trạng thái — không có chỗ nào khác biết buổi vừa xong.
            notificationDispatcher.sessionDoneReviewPt(session);
            touched.add(session.getTicket());
        }
        for (Ticket ticket : touched) {
            markUsedUpIfComplete(ticket);
        }
        log.info("Completed {} elapsed session(s) across {} ticket(s)", completed, touched.size());
        return completed;
    }

    /**
     * Vé chỉ USED_UP khi ĐÃ ĐẶT ĐỦ dayCount ngày và tất cả đã DONE. Vé còn ngày
     * chưa đặt thì vẫn ACTIVE — khách còn quyền dùng cho tới khi hết hạn, và
     * tiền chưa được giải ngân.
     */
    private void markUsedUpIfComplete(Ticket ticket) {
        if (ticket.getStatus() != TicketStatus.ACTIVE || cannotSettle(ticket)) {
            return;
        }
        List<TrainingSession> sessions = sessionRepository
                .findByTicket_IdOrderByDayIndexAsc(ticket.getId()).stream()
                .filter(s -> s.getStatus() != SessionStatus.CANCELLED)
                .toList();
        if (sessions.size() < ticket.getDayCount()) {
            return;
        }
        // V94: ngày khách tự huỷ cũng là trạng thái KẾT THÚC — nó vẫn tiêu một
        // ngày của vé (khách đã nhận tiền hoàn của ngày đó) nên phải tính vào
        // "đã dùng hết"; coi nó là chưa xong thì vé không bao giờ USED_UP và
        // tiền của gym kẹt trong escrow vĩnh viễn.
        if (sessions.stream().anyMatch(s -> s.getStatus() != SessionStatus.DONE
                && s.getStatus() != SessionStatus.CANCELLED_BY_CUSTOMER)) {
            return;
        }
        ticketLifecycle.transition(ticket, TicketStatus.USED_UP, "Đã dùng hết số ngày của vé");
        settlementService.settleTicketAfterFulfillment(ticket, "Ticket used up");
        ticketRepository.save(ticket);
        notificationDispatcher.ticketUsedUp(ticket);
    }

    @Override
    @Transactional
    public int expireOverdueTickets() {
        List<Ticket> overdue = ticketRepository
                .findByStatusAndExpiresAtBefore(TicketStatus.ACTIVE, LocalDateTime.now());
        for (Ticket ticket : overdue) {
            addonService.lockTicketForMutation(ticket);
            if (ticket.getStatus() != TicketStatus.ACTIVE || cannotSettle(ticket) || groupCannotSettle(ticket.getGroupClass())
                    || ticket.getExpiresAt() == null || !ticket.getExpiresAt().isBefore(LocalDateTime.now())) {
                continue;
            }
            if (cancellationRepository.existsByTrainingSession_Ticket_IdAndStatus(
                    ticket.getId(), com.fitmatch.common.enums.PtCancellationStatus.CREDIT_RESTORED)) {
                continue;
            }
            ticketLifecycle.transition(ticket, TicketStatus.EXPIRED, "Quá hạn sử dụng vé");
            // Câu 32: tiền tự về gym. settleTicketAfterFulfillment idempotent theo
            // settlementStatus nên chạy job hai lần không giải ngân hai lần.
            settlementService.settleTicketAfterFulfillment(ticket, "Ticket expired");
            ticketRepository.save(ticket);
            notificationDispatcher.ticketExpired(ticket);
        }
        if (!overdue.isEmpty()) {
            log.info("Expired {} ticket(s)", overdue.size());
        }
        return overdue.size();
    }

    private boolean cannotSettle(Ticket ticket) {
        return ticket != null && (ticket.getSettlementStatus() == com.fitmatch.common.enums.SettlementStatus.REFUND_PENDING
                || ticket.getSettlementStatus() == com.fitmatch.common.enums.SettlementStatus.DISPUTED);
    }

    private boolean groupCannotSettle(com.fitmatch.entity.GroupClass group) {
        return group != null && (group.getStartCheckedAt() == null
                || group.getState() == com.fitmatch.entity.GroupClass.State.CANCELLED);
    }

    @Override
    @Transactional(readOnly = true)
    public int notifyExpiringSoon() {
        // Cửa sổ hẹp đúng một ngày + job chạy mỗi ngày = mỗi vé được nhắc một
        // lần. Rẻ hơn nhiều so với thêm một cột cờ "đã nhắc" vào bảng vé.
        LocalDateTime from = LocalDateTime.now().plusDays(EXPIRY_WARNING_DAYS - 1L);
        LocalDateTime to = LocalDateTime.now().plusDays(EXPIRY_WARNING_DAYS);
        List<Ticket> expiring = ticketRepository
                .findByStatusAndExpiresAtBetween(TicketStatus.ACTIVE, from, to);
        for (Ticket ticket : expiring) {
            notificationDispatcher.ticketExpiringSoon(ticket, EXPIRY_WARNING_DAYS);
        }
        return expiring.size();
    }

    @Override
    @Transactional(readOnly = true)
    public int warnPtsWithoutRoster() {
        LocalDate today = LocalDate.now();
        LocalDate horizon = today.plusDays(ROSTER_HORIZON_DAYS);
        int warned = 0;
        for (PtProfile pt : ptProfileRepository.findByStatus(PtStatus.ACTIVE)) {
            long shifts = shiftAssignmentRepository
                    .countByPtProfile_IdAndActiveTrueAndWorkDateBetween(pt.getId(), today, horizon);
            if (shifts > 0) {
                continue;
            }
            // Gửi cho GYM chứ không gửi cho PT: trong mô hình mới PT không có
            // quyền tự sửa, nhắc PT chỉ tạo ra một thông báo họ không làm gì được.
            if (pt.getGymProfile() != null) {
                notificationDispatcher.ptNotRostered(
                        pt.getGymProfile().getUser(), pt.getDisplayName(), ROSTER_HORIZON_DAYS);
                warned++;
            }
        }
        return warned;
    }

    @Override
    @Transactional
    public int autoResolvePtCancellations() {
        return sessionPtCancellationService.autoResolveDueCancellations();
    }
}
