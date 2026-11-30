package com.fitmatch.service.impl;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.PtCancellationStatus;
import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.common.enums.TicketStatus;
import com.fitmatch.common.response.PageResponse;
import com.fitmatch.entity.PtLeaveRequest;
import com.fitmatch.common.enums.SettlementStatus;
import com.fitmatch.dto.ticket.SessionPtCancellationDto;
import com.fitmatch.entity.SessionPtCancellation;
import com.fitmatch.entity.Ticket;
import com.fitmatch.entity.TrainingSession;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.repository.SessionPtCancellationRepository;
import com.fitmatch.repository.TicketRepository;
import com.fitmatch.repository.TrainingSessionRepository;
import com.fitmatch.service.SessionPtCancellationService;
import com.fitmatch.service.WalletService;
import com.fitmatch.service.support.NotificationDispatcher;
import com.fitmatch.service.support.PtDayRefundCalculator;
import com.fitmatch.service.support.SessionLifecycle;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * PT hủy lịch trả lại lượt trên vé để khách đặt bù. Yêu cầu gia hạn được vận hành xét duyệt.
 * Các quyết định PENDING_CUSTOMER cũ vẫn được xử lý theo chính sách hoàn phụ phí trước đây.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionPtCancellationServiceImpl implements SessionPtCancellationService {
    private final com.fitmatch.service.SessionPtAddonService addonService;
    private final jakarta.persistence.EntityManager entityManager;
    private final com.fitmatch.service.LoyaltyService loyaltyService;

    private final SessionPtCancellationRepository cancellationRepository;
    private final TrainingSessionRepository sessionRepository;
    private final TicketRepository ticketRepository;
    private final WalletService walletService;
    private final PtDayRefundCalculator refundCalculator;
    private final SessionLifecycle sessionLifecycle;
    private final NotificationDispatcher notificationDispatcher;
    private final com.fitmatch.repository.PtProfileRepository ptProfileRepository;
    private final com.fitmatch.service.support.PtSlotValidator ptSlotValidator;

    @Override
    @Transactional(readOnly = true)
    public List<SessionPtCancellationDto> myPending(String customerUsername) {
        List<SessionPtCancellationDto> items = new ArrayList<>(cancellationRepository
                .findByTrainingSession_Ticket_Customer_UsernameAndStatusAndTrainingSession_StatusOrderByCreatedAtDesc(
                        customerUsername, PtCancellationStatus.CREDIT_RESTORED, SessionStatus.PT_REBOOK_AVAILABLE)
                .stream()
                .filter(c -> c.getTrainingSession().getTicket().getStatus() == TicketStatus.ACTIVE)
                .map(c -> SessionPtCancellationDto.of(c, BigDecimal.ZERO))
                .toList());
        items.addAll(sessionRepository
                .findByTicket_Customer_UsernameAndSessionDateBetweenAndStatusInOrderBySessionDateAsc(
                        customerUsername, LocalDate.now(), LocalDate.now().plusYears(1),
                        List.of(com.fitmatch.common.enums.SessionStatus.SCHEDULED))
                .stream()
                .map(s -> cancellationRepository.findFirstByTrainingSession_IdAndStatusOrderByIdDesc(
                        s.getId(), PtCancellationStatus.PENDING_CUSTOMER).orElse(null))
                .filter(java.util.Objects::nonNull)
                .map(c -> SessionPtCancellationDto.of(c,
                        refundCalculator.refundForOneDay(c.getTrainingSession().getTicket())
                                .add(addonService.paidForSession(c.getTrainingSession()))))
                .toList());
        return items;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<SessionPtCancellationDto> gymHistory(String gymUsername, Pageable pageable) {
        return PageResponse.of(cancellationRepository
                        .findByTrainingSession_Ticket_GymProfile_User_UsernameOrderByCreatedAtDesc(gymUsername, pageable),
                c -> SessionPtCancellationDto.of(c, BigDecimal.ZERO));
    }

    @Override
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public SessionPtCancellationDto cancelByPt(String ptUsername, Long sessionId,
            com.fitmatch.dto.ticket.PtSessionCancellationRequest request) {
        TrainingSession session = sessionRepository.findByIdAndPtProfile_User_Username(sessionId, ptUsername)
                .orElseThrow(() -> new ResourceNotFoundException("Training session", sessionId));
        addonService.lockForMutation(session);
        if (session.getGroupClass() != null) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Lớp nhóm do phòng gym quản lý");
        }
        if (session.getPtProfile() == null || !ptUsername.equals(session.getPtProfile().getUser().getUsername())) {
            throw new ResourceNotFoundException("Training session", sessionId);
        }
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        if (!canCancel(session, now)) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Chỉ có thể hủy buổi dạy chưa bắt đầu");
        }
        LocalDateTime begins = LocalDateTime.of(session.getSessionDate(), session.getPtSlotStart());
        if (!now.plusHours(24).isAfter(begins)
                && (request.getProposedDate() == null || request.getProposedSlotStart() == null)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Vui lòng đề xuất ca thay thế khi báo trước ít nhất 24 giờ");
        }
        if ((request.getProposedDate() == null) != (request.getProposedSlotStart() == null)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Đề xuất cần có cả ngày và giờ");
        }
        if (request.getProposedDate() != null) {
            if (!LocalDateTime.of(request.getProposedDate(), request.getProposedSlotStart()).isAfter(now)
                    || (request.getProposedDate().equals(session.getSessionDate())
                        && request.getProposedSlotStart().equals(session.getPtSlotStart()))) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Ca thay thế phải ở tương lai và khác ca bị hủy");
            }
            if (sessionRepository.existsByTicket_IdAndSessionDateAndStatusInAndIdNot(
                    session.getTicket().getId(), request.getProposedDate(),
                    com.fitmatch.service.support.SessionSchedulingValidator.CONSUMING_STATUSES, sessionId)) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Vé của khách đã có buổi tập vào ngày đề xuất");
            }
            ptProfileRepository.lockById(session.getPtProfile().getId()).orElseThrow();
            ptSlotValidator.resolveSlot(session.getPtProfile().getId(), session.getGymBranch().getId(),
                    request.getProposedDate(), request.getProposedSlotStart(), sessionId,
                    session.requiredPtMinutes());
        }
        SessionPtCancellation cancellation = restoreCredit(session, null, request.getReason().trim(), now);
        cancellation.setProposedDate(request.getProposedDate());
        cancellation.setProposedSlotStart(request.getProposedSlotStart());
        return SessionPtCancellationDto.of(cancellation, BigDecimal.ZERO);
    }

    @Override
    @Transactional
    public SessionPtCancellationDto requestExtension(String username, Long sessionId, String reason) {
        TrainingSession session = sessionRepository.findByIdAndTicket_Customer_Username(sessionId, username)
                .orElseThrow(() -> new ResourceNotFoundException("Training session", sessionId));
        addonService.lockForMutation(session);
        SessionPtCancellation c = cancellationRepository.findFirstByTrainingSession_IdAndStatusOrderByIdDesc(
                sessionId, PtCancellationStatus.CREDIT_RESTORED)
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_STATE, "Buổi này không còn lượt đặt bù"));
        if (session.getStatus() != SessionStatus.PT_REBOOK_AVAILABLE
                || session.getTicket().getStatus() != TicketStatus.ACTIVE
                || (session.getTicket().getSettlementStatus() != SettlementStatus.HELD
                    && session.getTicket().getSettlementStatus() != SettlementStatus.NONE)
                || "PENDING".equals(c.getExtensionStatus())) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Không thể gửi thêm yêu cầu gia hạn");
        }
        c.setExtensionStatus("PENDING");
        c.setExtensionReason(reason.trim());
        c.setExtensionRequestedAt(LocalDateTime.now());
        c.setExtensionDecision(null);
        c.setExtensionDays(null);
        c.setExtensionReviewedBy(null);
        c.setExtensionReviewedAt(null);
        return SessionPtCancellationDto.of(cancellationRepository.save(c), BigDecimal.ZERO);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<SessionPtCancellationDto> extensionRequests(Pageable pageable) {
        return PageResponse.of(cancellationRepository.findByExtensionStatusOrderByExtensionRequestedAtAsc(
                "PENDING", pageable), c -> SessionPtCancellationDto.of(c, BigDecimal.ZERO));
    }

    @Override
    @Transactional
    public SessionPtCancellationDto decideExtension(Long id, boolean approved, int days, String note, String actor) {
        SessionPtCancellation c = cancellationRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("PT cancellation", id));
        addonService.lockForMutation(c.getTrainingSession());
        if (!"PENDING".equals(c.getExtensionStatus())
                || c.getStatus() != PtCancellationStatus.CREDIT_RESTORED
                || c.getTrainingSession().getStatus() != SessionStatus.PT_REBOOK_AVAILABLE) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Yêu cầu không còn chờ duyệt");
        }
        Ticket ticket = c.getTrainingSession().getTicket();
        if (ticket.getStatus() != TicketStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Vé không còn sử dụng được");
        }
        if (ticket.getSettlementStatus() != SettlementStatus.HELD
                && ticket.getSettlementStatus() != SettlementStatus.NONE) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Vé đang có yêu cầu hoàn tiền hoặc tranh chấp");
        }
        if (approved) {
            if (days < 1 || days > 366 || ticket.getExpiresAt() == null) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Số ngày gia hạn phải từ 1 đến 366 và vé phải có hạn dùng");
            }
            LocalDateTime today = LocalDate.now().atStartOfDay();
            LocalDateTime base = ticket.getExpiresAt().isBefore(today) ? today : ticket.getExpiresAt();
            ticket.setExpiresAt(base.plusDays(days));
            ticketRepository.save(ticket);
        }
        c.setExtensionStatus(approved ? "APPROVED" : "REJECTED");
        c.setExtensionDays(approved ? days : 0);
        c.setExtensionDecision(note.trim());
        c.setExtensionReviewedBy(actor);
        c.setExtensionReviewedAt(LocalDateTime.now());
        cancellationRepository.save(c);
        notificationDispatcher.ptExtensionDecided(c);
        return SessionPtCancellationDto.of(c, BigDecimal.ZERO);
    }

    @Override
    @Transactional
    public void restoreForLeave(PtLeaveRequest leave, TrainingSession session) {
        addonService.lockForMutation(session);
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        if (canCancel(session, now)
                && session.getPtProfile().getId().equals(leave.getPtProfile().getId())) {
            restoreCredit(session, leave, leave.getReason(), now);
        }
    }

    private boolean canCancel(TrainingSession session, LocalDateTime now) {
        return session.getStatus() == SessionStatus.SCHEDULED
                && session.getTicket().getStatus() == TicketStatus.ACTIVE
                && session.getPtProfile() != null
                && session.getPtSlotStart() != null
                && LocalDateTime.of(session.getSessionDate(), session.getPtSlotStart()).isAfter(now);
    }

    private SessionPtCancellation restoreCredit(TrainingSession session, PtLeaveRequest leave,
                                                String reason, LocalDateTime cancelledAt) {
        LocalDateTime begins = LocalDateTime.of(session.getSessionDate(), session.getPtSlotStart());
        SessionPtCancellation cancellation = cancellationRepository.save(SessionPtCancellation.builder()
                .trainingSession(session)
                .leaveRequest(leave)
                .formerPtProfile(session.getPtProfile())
                .formerSessionDate(session.getSessionDate())
                .formerSlotStart(session.getPtSlotStart())
                .formerSlotEnd(session.getPtSlotEnd())
                .cancellationReason(reason)
                .lateCancellation(cancelledAt.plusHours(24).isAfter(begins))
                .status(PtCancellationStatus.CREDIT_RESTORED)
                .build());

        session.setPtProfile(null);
        session.setPtSlotStart(null);
        session.setPtSlotEnd(null);
        session.setCheckedInAt(null);
        session.setPtAcknowledgedAt(null);
        session.setGymAcknowledgedAt(null);
        session.setPtConfirmedAt(null);
        session.setPtConfirmedBy(null);
        session.setEvidenceUrl(null);
        sessionLifecycle.transition(session, SessionStatus.PT_REBOOK_AVAILABLE, "PT hủy lịch; đã trả lại lượt");
        sessionRepository.save(session);
        notificationDispatcher.sessionPtCreditRestored(cancellation);
        return cancellation;
    }

    @Override
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public SessionPtCancellationDto refund(String customerUsername, Long sessionId) {
        TrainingSession session = sessionRepository
                .findByIdAndTicket_Customer_Username(sessionId, customerUsername)
                .orElseThrow(() -> new ResourceNotFoundException("Training session", sessionId));
        addonService.lockForMutation(session);
        SessionPtCancellation cancellation = cancellationRepository
                .findFirstByTrainingSession_IdAndStatusOrderByIdDesc(
                        sessionId, PtCancellationStatus.PENDING_CUSTOMER)
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_STATE,
                        "Buổi tập này không có yêu cầu xử lý nào đang chờ bạn quyết định"));

        Ticket ticket = session.getTicket();
        BigDecimal amount = applyRefund(ticket, cancellation, session, false);
        log.info("Customer {} took the refund {} for session {} (cancellation {})",
                customerUsername, amount, sessionId, cancellation.getId());
        return SessionPtCancellationDto.of(cancellation, BigDecimal.ZERO);
    }

    @Override
    @Transactional
    public void markReplaced(Long sessionId) {
        cancellationRepository
                .findFirstByTrainingSession_IdAndStatusInOrderByIdDesc(
                        sessionId, List.of(PtCancellationStatus.PENDING_CUSTOMER, PtCancellationStatus.CREDIT_RESTORED))
                .ifPresent(c -> {
                    c.setStatus(PtCancellationStatus.REPLACED);
                    c.setResolvedAt(LocalDateTime.now());
                    cancellationRepository.save(c);
                    log.info("Session {} got a replacement PT — cancellation {} closed",
                            sessionId, c.getId());
                });
    }

    @Override
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public int autoResolveDueCancellations() {
        // Tới ngày tập mà khách chưa quyết thì hệ thống hoàn thay. Khách không
        // được thiệt chỉ vì quên thao tác, và buổi không được đi vào DONE trong
        // khi vẫn còn một khoản treo chưa xử lý.
        List<SessionPtCancellation> due = cancellationRepository.findPendingDueBy(
                PtCancellationStatus.PENDING_CUSTOMER, LocalDate.now());
        int resolved = 0;
        for (SessionPtCancellation cancellation : due) {
            TrainingSession session = cancellation.getTrainingSession();
            addonService.lockForMutation(session);
            entityManager.refresh(cancellation, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
            if (cancellation.getStatus() != PtCancellationStatus.PENDING_CUSTOMER) {
                continue;
            }
            // Khách đã tự chọn PT khác trong lúc chờ: buổi có PT trở lại thì
            // không còn gì để hoàn.
            if (session.getPtProfile() != null) {
                cancellation.setStatus(PtCancellationStatus.REPLACED);
                cancellation.setResolvedAt(LocalDateTime.now());
                cancellationRepository.save(cancellation);
                resolved++;
                continue;
            }
            try {
                applyRefund(session.getTicket(), cancellation, session, true);
                resolved++;
            } catch (BusinessException e) {
                // Vé đã rời HELD (hiếm — xem javadoc lớp): đóng dòng lại thay vì
                // để nó quay lại mỗi lần job chạy, và ghi log để vận hành thấy.
                log.warn("Cannot auto-refund cancellation {} on session {}: {}",
                        cancellation.getId(), session.getId(), e.getMessage());
                cancellation.setStatus(PtCancellationStatus.REPLACED);
                cancellation.setResolvedAt(LocalDateTime.now());
                cancellationRepository.save(cancellation);
            }
        }
        if (resolved > 0) {
            log.info("Auto-resolved {} pending PT cancellation(s)", resolved);
        }
        return resolved;
    }

    /**
     * Chuyển tiền và đóng quyết định treo. Cập nhật {@code ticket.ptRefundedAmount}
     * TRƯỚC khi ghi ví: đó là con số mà {@code PartialRefundCalculator} trừ đi khi
     * hoàn cả vé về sau, và là chốt chặn duy nhất giữ cho tổng hoàn không vượt
     * số khách đã trả.
     */
    private BigDecimal applyRefund(Ticket ticket, SessionPtCancellation cancellation,
                                   TrainingSession session, boolean auto) {
        if (ticket.getSettlementStatus() != SettlementStatus.HELD) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "Không thể hoàn phụ phí HLV: tiền của vé đang ở trạng thái "
                            + ticket.getSettlementStatus()
                            + ". Vui lòng chọn HLV thay thế cho buổi này.");
        }
        BigDecimal amount = refundCalculator.refundForOneDay(ticket);
        BigDecimal addonRefund = addonService.refundSession(session, BigDecimal.valueOf(100));
        if (addonRefund == null) addonRefund = BigDecimal.ZERO;
        if (amount.signum() > 0) {
            BigDecimal already = ticket.getPtRefundedAmount() == null
                    ? BigDecimal.ZERO : ticket.getPtRefundedAmount();
            ticket.setPtRefundedAmount(already.add(amount));
            ticketRepository.save(ticket);
            walletService.refundToCustomerForTicket(ticket.getGymProfile().getId(),
                    ticket.getCustomer(), ticket.getId(), amount);
            loyaltyService.reconcileEarnedPoints(ticket, ticket.remainingBasePaid());
        }

        cancellation.setStatus(PtCancellationStatus.REFUNDED);
        amount = amount.add(addonRefund);
        cancellation.setRefundAmount(amount);
        cancellation.setResolvedAt(LocalDateTime.now());
        cancellationRepository.save(cancellation);

        sessionLifecycle.recordNote(session, (auto ? "Tự động hoàn " : "Khách chọn hoàn ")
                + amount + " đ phụ phí HLV (lượt hủy #" + cancellation.getId() + ")");
        sessionRepository.save(session);

        if (auto) {
            notificationDispatcher.sessionPtAutoRefunded(session, amount);
        }
        return amount;
    }
}
