package com.fitmatch.service;

import com.fitmatch.common.enums.*;
import com.fitmatch.dto.payment.PaymentOrderResponse;
import com.fitmatch.entity.*;
import com.fitmatch.exception.*;
import com.fitmatch.repository.*;
import com.fitmatch.service.support.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.math.*;
import java.time.*;
import java.util.*;

@Service @RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class SessionPtAddonService {
    private final SessionPtAddonRepository addons;
    private final TrainingSessionRepository sessions;
    private final TicketRepository tickets;
    private final PaymentOrderRepository orders;
    private final PaymentTransactionRepository transactions;
    private final PtProfileRepository pts;
    private final PtSlotValidator slots;
    private final VietQrFactory qr;
    private final WalletService wallet;
    private final SessionLifecycle lifecycle;
    private final SessionCancelRefundCalculator refunds;
    private final EntityManager entityManager;

    public record Request(Long ptId, LocalTime slotStart) {}
    public record Quote(BigDecimal amount, LocalDateTime cutoff, int holdMinutes) {}
    public record RefundPreview(BigDecimal paid, BigDecimal full, BigDecimal partial, BigDecimal retained) {}
    public record Response(Long id, Long sessionId, PtAddonStatus status, BigDecimal amount,
                           BigDecimal refundedAmount, LocalDateTime holdExpiresAt, PaymentOrderResponse paymentOrder,
                           boolean paymentNeedsReview) {}

    private static LocalDateTime now() { return LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh")); }
    private BusinessException invalid(String reason) { return new BusinessException(ErrorCode.INVALID_STATE, reason); }

    private TrainingSession owned(String username, Long sessionId) {
        return sessions.findByIdAndTicket_Customer_Username(sessionId, username)
                .orElseThrow(() -> new ResourceNotFoundException("Training session", sessionId));
    }
    private void lock(TrainingSession session) {
        tickets.lockById(session.getTicket().getId()).orElseThrow();
        entityManager.refresh(session.getTicket(), LockModeType.PESSIMISTIC_WRITE);
        entityManager.refresh(session, LockModeType.PESSIMISTIC_WRITE);
    }
    public void lockForMutation(TrainingSession session) { lock(session); }
    public void lockTicketForMutation(Ticket ticket) {
        tickets.lockById(ticket.getId()).orElseThrow();
        entityManager.refresh(ticket, LockModeType.PESSIMISTIC_WRITE);
    }
    public BigDecimal paidForSession(TrainingSession session) {
        return addons.findBySession_IdAndStatus(session.getId(), PtAddonStatus.APPLIED).stream()
                .map(a -> a.getAmount().subtract(a.getRefundedAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
    public RefundPreview previewTicket(Ticket ticket) {
        List<SessionPtAddon> all = new ArrayList<>(addons.findBySession_Ticket_IdAndStatus(ticket.getId(), PtAddonStatus.APPLIED));
        all.addAll(addons.findBySession_Ticket_IdAndStatus(ticket.getId(), PtAddonStatus.REFUNDED));
        BigDecimal paid = BigDecimal.ZERO, full = BigDecimal.ZERO, partial = BigDecimal.ZERO;
        for (var addon : all) {
            BigDecimal remaining = addon.getAmount().subtract(addon.getRefundedAmount());
            paid = paid.add(addon.getAmount()); full = full.add(remaining);
            if (addon.getSession().getSessionDate().isAfter(now().toLocalDate())) partial = partial.add(remaining);
        }
        return new RefundPreview(paid, full, partial, full.subtract(partial));
    }
    public BigDecimal quotedRefund(TrainingSession session) {
        BigDecimal percent = refunds.quote(session).percent();
        return addons.findBySession_IdAndStatus(session.getId(), PtAddonStatus.APPLIED).stream()
                .map(a -> a.getAmount().multiply(percent).divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP)
                        .min(a.getAmount().subtract(a.getRefundedAmount())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
    private void eligible(TrainingSession session) {
        Ticket ticket = session.getTicket();
        if (ticket.getStatus() != TicketStatus.ACTIVE || session.getStatus() != SessionStatus.SCHEDULED
                || !ticket.getGymProfile().isActive() || ticket.getGymProfile().getVerificationStatus() != VerificationStatus.APPROVED
                || !session.getSessionDate().isAfter(now().toLocalDate())
                || (ticket.getExpiresAt() != null && !ticket.getExpiresAt().isAfter(now()))
                || (ticket.getSettlementStatus() != SettlementStatus.HELD && ticket.getSettlementStatus() != SettlementStatus.NONE)) {
            throw invalid("Buổi tập không còn đủ điều kiện bổ sung PT (hạn là 00:00 ngày tập)");
        }
        if (ticket.isWithPt() || session.isPtAddonPaid() || session.getPtProfile() != null) {
            throw invalid("Buổi tập đã có quyền PT — vui lòng chọn hoặc đổi PT thay vì mua lại");
        }
    }
    private BigDecimal price(TrainingSession session) {
        BigDecimal price = session.getTicket().getTicketType().getPtSurchargePerDay();
        if (price == null || price.signum() <= 0) throw invalid("Loại vé này chưa có phụ phí PT để mua bổ sung");
        return price.setScale(0, RoundingMode.HALF_UP);
    }
    public Quote quote(String username, Long sessionId, Request request) {
        TrainingSession session = owned(username, sessionId);
        eligible(session);
        resolve(session, request);
        return new Quote(price(session), session.getSessionDate().atStartOfDay(), 15);
    }
    private PtSlotValidator.ResolvedSlot resolve(TrainingSession session, Request request) {
        if (request == null || request.ptId() == null || request.slotStart() == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn PT và giờ bắt đầu");
        }
        return slots.resolveSlot(request.ptId(), session.getGymBranch().getId(), session.getSessionDate(),
                request.slotStart(), session.getId(), session.getTicket().getMinutesPerDay());
    }
    public Response create(String username, Long sessionId, Request request, String key, BigDecimal expectedAmount) {
        if (request == null || request.ptId() == null || request.slotStart() == null || key == null || key.isBlank() || key.length() > 80) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Lựa chọn PT hoặc idempotency key không hợp lệ");
        }
        TrainingSession session = owned(username, sessionId);
        lock(session);
        var existing = addons.findBySession_IdAndIdempotencyKey(sessionId, key);
        if (existing.isPresent()) {
            var addon = existing.get();
            if (!addon.getPtProfile().getId().equals(request.ptId()) || !addon.getSlotStart().equals(request.slotStart())) {
                throw invalid("Idempotency key đã được dùng cho lựa chọn khác");
            }
            return response(addon);
        }
        eligible(session);
        if (expectedAmount == null || price(session).compareTo(expectedAmount) != 0) {
            throw invalid("Giá PT đã thay đổi — vui lòng tải lại báo giá trước khi thanh toán");
        }
        for (var old : addons.findBySession_IdAndStatus(sessionId, PtAddonStatus.PENDING_PAYMENT)) {
            if (old.getHoldExpiresAt().isAfter(now())) throw invalid("Buổi này đang có yêu cầu PT chờ thanh toán");
            close(old, PtAddonStatus.EXPIRED);
        }
        addons.flush();
        pts.lockById(request.ptId()).orElseThrow(() -> new ResourceNotFoundException("PT", request.ptId()));
        var slot = resolve(session, request);
        LocalDateTime expires = now().plusMinutes(15);
        if (expires.isAfter(session.getSessionDate().atStartOfDay())) expires = session.getSessionDate().atStartOfDay();
        var addon = addons.saveAndFlush(SessionPtAddon.builder().session(session)
                .ptProfile(pts.findById(request.ptId()).orElseThrow()).sessionDate(session.getSessionDate())
                .slotStart(slot.startTime()).slotEnd(slot.endTime()).amount(price(session))
                .status(PtAddonStatus.PENDING_PAYMENT).holdExpiresAt(expires).idempotencyKey(key).build());
        String ref = "FM" + addon.getId() + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        orders.saveAndFlush(PaymentOrder.builder().ptAddon(addon).refCode(ref).amount(addon.getAmount())
                .expiresAt(expires).qrContent(qr.build(addon.getAmount(), ref)).build());
        return response(addon);
    }
    public List<Response> list(String username, Long sessionId) {
        owned(username, sessionId);
        return addons.findBySession_IdOrderByIdDesc(sessionId).stream().map(this::response).toList();
    }
    public Response get(String username, Long id) {
        var addon = require(id);
        owned(username, addon.getSession().getId());
        return response(addon);
    }
    public Response cancel(String username, Long id) {
        var addon = require(id);
        owned(username, addon.getSession().getId());
        lock(addon.getSession());
        entityManager.refresh(addon);
        if (addon.getStatus() == PtAddonStatus.PENDING_PAYMENT) close(addon, PtAddonStatus.CANCELLED);
        else if (addon.getStatus() == PtAddonStatus.APPLIED) throw invalid("PT đã thanh toán; hãy dùng thao tác đổi PT hoặc hủy buổi");
        return response(addon);
    }
    /** Called inside the webhook transaction; false means real money needs reconciliation. */
    public boolean applyPaid(PaymentOrder order) {
        SessionPtAddon addon = order.getPtAddon();
        TrainingSession session = addon.getSession();
        lock(session);
        entityManager.refresh(addon);
        if (addon.getStatus() == PtAddonStatus.APPLIED) return true;
        if (addon.getStatus() != PtAddonStatus.PENDING_PAYMENT || !addon.getHoldExpiresAt().isAfter(now())) return failPaid(addon);
        try {
            eligible(session);
            if (!session.getSessionDate().equals(addon.getSessionDate())) return failPaid(addon);
            pts.lockById(addon.getPtProfile().getId()).orElseThrow();
            // Temporarily stop counting this hold, then validate the current shift and other holds.
            addon.setStatus(PtAddonStatus.APPLIED);
            addons.saveAndFlush(addon);
            var slot = resolve(session, new Request(addon.getPtProfile().getId(), addon.getSlotStart()));
            session.setPtProfile(addon.getPtProfile());
            session.setPtSlotStart(slot.startTime()); session.setPtSlotEnd(slot.endTime());
            session.setPtAddonPaid(true);
            // Additional paid funds must invalidate stale settlement/expiry transactions,
            // even when settlementStatus was already HELD before this payment.
            entityManager.lock(session.getTicket(), LockModeType.PESSIMISTIC_FORCE_INCREMENT);
            wallet.getOrCreate(session.getTicket().getGymProfile());
            wallet.holdForTicket(session.getTicket().getGymProfile().getId(), session.getTicket().getId(), addon.getAmount());
            session.getTicket().setSettlementStatus(SettlementStatus.HELD);
            lifecycle.recordNote(session, "Thanh toán PT bổ sung #" + addon.getId() + ": " + addon.getAmount() + " đ");
            sessions.save(session); tickets.save(session.getTicket());
            return true;
        } catch (BusinessException e) {
            addon.setStatus(PtAddonStatus.CANCELLED);
            addons.save(addon);
            return false;
        }
    }
    public void expire(PaymentOrder order) {
        var addon = order.getPtAddon();
        if (addon.getStatus() == PtAddonStatus.PENDING_PAYMENT) close(addon, PtAddonStatus.EXPIRED);
    }
    public BigDecimal refundSession(TrainingSession session, BigDecimal percent) {
        lock(session);
        cancelPending(session);
        BigDecimal total = BigDecimal.ZERO;
        for (var addon : addons.findBySession_IdAndStatus(session.getId(), PtAddonStatus.APPLIED)) {
            BigDecimal amount = addon.getAmount().multiply(percent).divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP)
                    .min(addon.getAmount().subtract(addon.getRefundedAmount()));
            if (amount.signum() > 0) wallet.refundToCustomerForTicket(session.getTicket().getGymProfile().getId(),
                    session.getTicket().getCustomer(), session.getTicket().getId(), amount);
            addon.setRefundedAmount(addon.getRefundedAmount().add(amount)); addon.setStatus(PtAddonStatus.REFUNDED);
            addons.save(addon); total = total.add(amount);
        }
        session.setPtAddonPaid(false);
        return total;
    }
    public void cancelPending(TrainingSession session) {
        for (var addon : addons.findBySession_IdAndStatus(session.getId(), PtAddonStatus.PENDING_PAYMENT)) {
            close(addon, PtAddonStatus.CANCELLED);
        }
    }
    /** Refund all, or refund only future sessions and retain elapsed PT fees for settlement. */
    public BigDecimal refundTicket(Ticket ticket, boolean full) {
        lockTicketForMutation(ticket);
        for (var addon : addons.findBySession_Ticket_IdAndStatus(ticket.getId(), PtAddonStatus.PENDING_PAYMENT)) close(addon, PtAddonStatus.CANCELLED);
        BigDecimal retained = BigDecimal.ZERO;
        for (var addon : addons.findBySession_Ticket_IdAndStatus(ticket.getId(), PtAddonStatus.APPLIED)) {
            if (full || addon.getSession().getSessionDate().isAfter(now().toLocalDate())) {
                refundSession(addon.getSession(), BigDecimal.valueOf(100));
            } else retained = retained.add(addon.getAmount().subtract(addon.getRefundedAmount()));
        }
        {
            for (var addon : addons.findBySession_Ticket_IdAndStatus(ticket.getId(), PtAddonStatus.REFUNDED)) {
                if (!full && !addon.getSession().getSessionDate().isAfter(now().toLocalDate())) continue;
                BigDecimal remaining = addon.getAmount().subtract(addon.getRefundedAmount());
                if (remaining.signum() > 0) {
                    wallet.refundToCustomerForTicket(ticket.getGymProfile().getId(), ticket.getCustomer(), ticket.getId(), remaining);
                    addon.setRefundedAmount(addon.getAmount()); addons.save(addon);
                }
            }
        }
        // Fees retained after an earlier partial session cancellation also belong to the gym.
        BigDecimal net = addons.remainingPaidForTicket(ticket.getId());
        return net == null ? retained : net;
    }
    private SessionPtAddon require(Long id) { return addons.findById(id).orElseThrow(() -> new ResourceNotFoundException("PT add-on", id)); }
    private boolean failPaid(SessionPtAddon addon) {
        if (addon.getStatus() == PtAddonStatus.PENDING_PAYMENT) {
            addon.setStatus(PtAddonStatus.CANCELLED); addons.save(addon);
        }
        return false;
    }
    private void close(SessionPtAddon addon, PtAddonStatus status) {
        addon.setStatus(status); addons.save(addon);
        orders.findByPtAddon_Id(addon.getId()).filter(o -> o.getStatus() == PaymentStatus.PENDING).ifPresent(o -> {
            o.setStatus(status == PtAddonStatus.EXPIRED ? PaymentStatus.EXPIRED : PaymentStatus.CANCELLED); orders.save(o);
        });
    }
    private Response response(SessionPtAddon addon) {
        PaymentOrder order = orders.findByPtAddon_Id(addon.getId()).orElse(null);
        return new Response(addon.getId(), addon.getSession().getId(), addon.getStatus(), addon.getAmount(),
                addon.getRefundedAmount(), addon.getHoldExpiresAt(), order == null ? null : PaymentOrderResponse.of(order),
                order != null && transactions.existsByPaymentOrder_IdAndReconStatus(order.getId(), ReconStatus.NEEDS_REVIEW));
    }
}
