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
    private final BranchCapacityValidator capacity;

    public record Request(Long ptId, LocalTime slotStart, int extraHours, int extraBlocks) {
        public Request(Long ptId, LocalTime slotStart) {
            this(ptId, slotStart, 0, 0);
        }

        public Request(Long ptId, LocalTime slotStart, int extraHours) {
            this(ptId, slotStart, extraHours, 0);
        }

        boolean isExtension() { return extraBlocks > 0 || extraHours > 0; }
    }
    public record Quote(BigDecimal amount, LocalDateTime cutoff, int holdMinutes) {}
    public record RefundPreview(BigDecimal paid, BigDecimal full, BigDecimal partial, BigDecimal retained) {}
    public record Response(Long id, Long sessionId, PtAddonStatus status, BigDecimal amount,
                           BigDecimal refundedAmount, LocalDateTime holdExpiresAt, PaymentOrderResponse paymentOrder,
                           boolean paymentNeedsReview, int extraHours, int extraBlocks) {}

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
            if (canRefundAddonPartially(addon.getSession())) partial = partial.add(remaining);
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
    private void eligible(TrainingSession session, Request request) {
        Ticket ticket = session.getTicket();
        if (ticket.getStatus() != TicketStatus.ACTIVE || session.getStatus() != SessionStatus.SCHEDULED
                || !ticket.getGymProfile().isActive() || ticket.getGymProfile().getVerificationStatus() != VerificationStatus.APPROVED
                || !session.getSessionDate().isAfter(now().toLocalDate())
                || (ticket.getExpiresAt() != null && !ticket.getExpiresAt().isAfter(now()))
                || (ticket.getSettlementStatus() != SettlementStatus.HELD && ticket.getSettlementStatus() != SettlementStatus.NONE)) {
            throw invalid("Buổi tập không còn đủ điều kiện bổ sung PT (hạn là 00:00 ngày tập)");
        }
        if (request.extraHours() < 0 || request.extraHours() > 4 || request.extraBlocks() < 0
                || request.extraBlocks() > 1 || request.extraHours() > 0 && request.extraBlocks() > 0) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Mỗi lần chỉ mua thêm một suất PT.");
        }
        if (session.getGroupClass() != null) {
            throw invalid("Thời lượng tập do buổi lớp nhóm quy định");
        }
        if (request.isExtension()) {
            if (!ticket.isWithPt() || session.getPtProfile() == null
                    || !session.getPtProfile().getId().equals(request.ptId())
                    || session.getPtSlotStart() == null || session.getPtSlotEnd() == null
                    || !session.getPtSlotEnd().equals(request.slotStart())) {
                throw invalid("Chọn giờ bổ sung liền sau buổi đã có PT của vé.");
            }
        } else if (ticket.isWithPt() || session.isPtAddonPaid() || session.getPtProfile() != null) {
            throw invalid("Buổi tập đã có quyền PT — vui lòng chọn hoặc đổi PT thay vì mua lại");
        }
    }

    private int baseMinutes(Ticket ticket) {
        return ticket.getMinutesPerDay() == null ? 60 : ticket.getMinutesPerDay();
    }

    private int extraMinutes(Ticket ticket, Request request) {
        return request.extraBlocks() > 0 ? baseMinutes(ticket) * request.extraBlocks() : 60 * request.extraHours();
    }

    private void validateNewExtension(Ticket ticket, Request request) {
        // Existing clients can still submit hours when they match the purchased ticket's duration.
        if (request.extraHours() > 0) {
            int base = baseMinutes(ticket);
            int minutes = extraMinutes(ticket, request);
            if (minutes != base) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                        "Thời lượng mua thêm phải bằng đúng một buổi ghi trên vé.");
            }
        }
    }

    private BigDecimal price(TrainingSession session, Request request) {
        Ticket ticket = session.getTicket();
        boolean extending = request.isExtension();
        BigDecimal price = extending && ticket.getPtSurchargePerDay() != null
                ? ticket.getPtSurchargePerDay() : ticket.getTicketType().getPtSurchargePerDay();
        if (price == null || price.signum() <= 0) throw invalid("Loại vé này chưa có phụ phí PT để mua bổ sung");
        BigDecimal total = extending ? price.multiply(BigDecimal.valueOf(extraMinutes(ticket, request)))
                .divide(BigDecimal.valueOf(baseMinutes(ticket)), 0, RoundingMode.HALF_UP)
                : price.setScale(0, RoundingMode.HALF_UP);
        if (total.signum() <= 0) throw invalid("Phụ phí PT ngoài thời lượng vé chưa được thiết lập.");
        return total;
    }
    public Quote quote(String username, Long sessionId, Request request) {
        TrainingSession session = owned(username, sessionId);
        if (request == null) throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn PT và giờ bắt đầu");
        eligible(session, request);
        validateNewExtension(session.getTicket(), request);
        resolve(session, request);
        return new Quote(price(session, request), session.getSessionDate().atStartOfDay(), 15);
    }
    private PtSlotValidator.ResolvedSlot resolve(TrainingSession session, Request request) {
        if (request == null || request.ptId() == null || request.slotStart() == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Vui lòng chọn PT và giờ bắt đầu");
        }
        if (request.isExtension()) {
            long minutes = Duration.between(session.getPtSlotStart(), session.getPtSlotEnd()).toMinutes();
            var slot = slots.resolveSlot(request.ptId(), session.getGymBranch().getId(), session.getSessionDate(),
                    session.getPtSlotStart(), session.getId(), Math.toIntExact(minutes + extraMinutes(session.getTicket(), request)));
            capacity.assertAvailable(session, request.slotStart(), slot.endTime());
            return slot;
        }
        var slot = slots.resolveSlot(request.ptId(), session.getGymBranch().getId(), session.getSessionDate(),
                request.slotStart(), session.getId(), session.getTicket().getMinutesPerDay());
        if (session.getTicket().isSingleSlotRequired() && slot.slots().size() != 1) {
            throw invalid("Chọn một khung giờ có thời lượng đúng bằng một buổi trên vé.");
        }
        return slot;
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
            if (!addon.getPtProfile().getId().equals(request.ptId()) || !addon.getSlotStart().equals(request.slotStart())
                    || addon.getExtraHours() != request.extraHours() || addon.getExtraBlocks() != request.extraBlocks()) {
                throw invalid("Idempotency key đã được dùng cho lựa chọn khác");
            }
            return response(addon);
        }
        eligible(session, request);
        validateNewExtension(session.getTicket(), request);
        BigDecimal amount = price(session, request);
        if (expectedAmount == null || amount.compareTo(expectedAmount) != 0) {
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
                .slotStart(request.slotStart()).slotEnd(slot.endTime()).amount(amount)
                .extraHours(request.extraHours()).extraBlocks(request.extraBlocks())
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
            Request request = new Request(addon.getPtProfile().getId(), addon.getSlotStart(),
                    addon.getExtraHours(), addon.getExtraBlocks());
            eligible(session, request);
            if (!session.getSessionDate().equals(addon.getSessionDate())) return failPaid(addon);
            pts.lockById(addon.getPtProfile().getId()).orElseThrow();
            // Temporarily stop counting this hold, then validate the current shift and other holds.
            addon.setStatus(PtAddonStatus.APPLIED);
            addons.saveAndFlush(addon);
            var slot = resolve(session, request);
            if (!slot.endTime().equals(addon.getSlotEnd())) {
                throw invalid("Khung giờ PT đã thay đổi; cần đối soát khoản thanh toán.");
            }
            // Additional paid funds must invalidate stale settlement/expiry transactions,
            // even when settlementStatus was already HELD before this payment.
            entityManager.lock(session.getTicket(), LockModeType.PESSIMISTIC_FORCE_INCREMENT);
            wallet.getOrCreate(session.getTicket().getGymProfile());
            wallet.holdForTicket(session.getTicket().getGymProfile().getId(), session.getTicket().getId(), addon.getAmount());
            session.getTicket().setSettlementStatus(SettlementStatus.HELD);
            session.setPtProfile(addon.getPtProfile());
            session.setPtSlotStart(slot.startTime()); session.setPtSlotEnd(slot.endTime());
            if (request.isExtension()) {
                session.setPaidPtDurationMinutes(Math.toIntExact(Duration.between(slot.startTime(), slot.endTime()).toMinutes()));
            } else {
                session.setPtAddonPaid(true);
            }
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
        session.setPaidPtDurationMinutes(null);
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
            if (full || canRefundAddonPartially(addon.getSession())) {
                refundSession(addon.getSession(), BigDecimal.valueOf(100));
            } else retained = retained.add(addon.getAmount().subtract(addon.getRefundedAmount()));
        }
        {
            for (var addon : addons.findBySession_Ticket_IdAndStatus(ticket.getId(), PtAddonStatus.REFUNDED)) {
                if (!full && !canRefundAddonPartially(addon.getSession())) continue;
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
    private boolean canRefundAddonPartially(TrainingSession session) {
        return session.getStatus() != SessionStatus.CANCELLED_BY_CUSTOMER
                && (session.getStatus() == SessionStatus.PT_REBOOK_AVAILABLE
                    || session.getSessionDate().isAfter(now().toLocalDate()));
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
                order != null && transactions.existsByPaymentOrder_IdAndReconStatus(order.getId(), ReconStatus.NEEDS_REVIEW),
                addon.getExtraHours(), addon.getExtraBlocks());
    }
}
