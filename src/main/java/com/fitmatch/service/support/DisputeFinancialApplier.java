package com.fitmatch.service.support;

import com.fitmatch.common.enums.DisputeResolution;
import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.SettlementStatus;
import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.common.enums.TicketStatus;
import com.fitmatch.common.enums.PtAddonStatus;
import com.fitmatch.entity.Dispute;
import com.fitmatch.entity.Ticket;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.repository.TicketRepository;
import com.fitmatch.repository.TrainingSessionRepository;
import com.fitmatch.repository.SessionPtAddonRepository;
import com.fitmatch.service.SessionPtAddonService;
import java.math.RoundingMode;
import java.util.ArrayList;
import com.fitmatch.service.SettlementService;
import com.fitmatch.service.WalletService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Áp dụng quyết định tranh chấp vào ví/thanh toán (UC-067). Tiền của booking
 * tranh chấp đã được kéo về held khi mở (settlement = DISPUTED), nên mọi kết
 * quả đều thao tác trên held: hoàn cho khách (refundFromHeld) và/hoặc chuyển
 * phần còn lại về Gym (moveToPending). Bảo toàn: refund + giữ lại = held.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DisputeFinancialApplier {

    private final WalletService walletService;
    private final SettlementService settlementService;
    private final TicketRepository ticketRepository;
    private final NotificationDispatcher notificationDispatcher;
    private final TrainingSessionRepository sessions;
    private final SessionPtAddonRepository addons;
    private final TicketLifecycle ticketLifecycle;
    private final SessionLifecycle sessionLifecycle;
    private final SessionPtAddonService addonService;
    private final TicketPromotionReleaser promotions;

    public void apply(Dispute dispute, DisputeResolution resolution, BigDecimal refundAmount) {
        Ticket ticket = dispute.getTicket();
        BigDecimal held = capToTicketFunds(dispute, ticket);
        Long gymId = ticket.getGymProfile().getId();

        if (held.compareTo(BigDecimal.ZERO) <= 0) {
            boolean refundLike = resolution == DisputeResolution.REFUND_FULL
                    || resolution == DisputeResolution.REFUND_PARTIAL
                    || resolution == DisputeResolution.SPLIT
                    || resolution == DisputeResolution.PENALTY;
            if (ticket.getSettlementStatus() == SettlementStatus.RELEASED
                    || ticket.getSettlementStatus() == SettlementStatus.REFUNDED) {
                if (refundLike) {
                    throw new BusinessException(ErrorCode.INVALID_STATE,
                            "Tiền đã kết toán (" + ticket.getSettlementStatus()
                                    + "); quyết định này cần thu hồi thủ công — không tự hoàn được");
                }
                return;
            }
            // Chỉ dọn trạng thái của vé mà chính tranh chấp này đã treo lên. Vé
            // đang PENDING_RELEASE/HELD mà tranh chấp không giữ đồng nào thì để
            // yên — đặt NONE ở đây sẽ xoá mất chỗ neo của tiền đang chờ.
            if (ticket.getSettlementStatus() == SettlementStatus.DISPUTED) {
                ticket.setSettlementStatus(SettlementStatus.NONE);
                ticketRepository.save(ticket);
            }
            return;
        }

        BigDecimal refund = switch (resolution) {
            case REFUND_FULL, PENALTY -> held;
            case RELEASE_TO_GYM, NO_ACTION -> BigDecimal.ZERO;
            case REFUND_PARTIAL, SPLIT -> {
                if (refundAmount == null || refundAmount.compareTo(BigDecimal.ZERO) <= 0
                        || refundAmount.compareTo(held) > 0) {
                    throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                            "refundAmount phải > 0 và <= số tiền đang giữ " + held);
                }
                yield refundAmount;
            }
        };
        if (ticket.getStatus() == TicketStatus.ACTIVE) {
            applyToActiveTicket(dispute, resolution, refund);
            return;
        }
        BigDecimal toGym = held.subtract(refund);

        if (refund.compareTo(BigDecimal.ZERO) > 0) {
            recordTicketRefund(dispute, refund);
            walletService.refundToCustomerForTicket(gymId, ticket.getCustomer(), ticket.getId(), refund);
            if (ticket.getCustomer() != null) {
                notificationDispatcher.refundCreditedToWallet(ticket.getCustomer(), refund, ticket.getId());
            }
        }
        if (toGym.compareTo(BigDecimal.ZERO) > 0) {
            walletService.moveToPendingForTicket(gymId, ticket.getId(), toGym);
        }
        if (refund.signum() > 0) {
            promotions.reconcileEarnedPoints(ticket, ticket.remainingBasePaid());
        }
        // Tranh chấp cấp buổi chỉ đóng băng giá trị một ngày; phần còn lại của vé
        // vẫn nằm ở pending và settlementAmount đang giữ đúng con số đó (xem
        // TicketDisputeServiceImpl#protectFunds). Cộng vào chứ không ghi đè —
        // ghi đè là bỏ rơi phần dư: vé rời PENDING_RELEASE nên job giải ngân
        // không bao giờ quét tới, tiền kẹt ở pending vĩnh viễn.
        BigDecimal stillPending = ticket.getSettlementAmount() != null
                ? ticket.getSettlementAmount() : BigDecimal.ZERO;
        BigDecimal pendingTotal = stillPending.add(toGym);
        if (pendingTotal.compareTo(BigDecimal.ZERO) > 0) {
            ticket.setSettlementStatus(SettlementStatus.PENDING_RELEASE);
            ticket.setSettlementAmount(pendingTotal);
            // Giữ mốc cũ nếu vé đã từng chờ giải ngân: nó là điểm neo của CẢ hạn
            // giữ tiền lẫn hạn khiếu nại (DisputeWindow), và gym không đáng bị
            // dời hạn thêm một chu kỳ vì một tranh chấp đã có kết luận.
            if (ticket.getSettlementPendingAt() == null) {
                ticket.setSettlementPendingAt(LocalDateTime.now());
            }
        } else {
            ticket.setSettlementStatus(SettlementStatus.REFUNDED);
            ticket.setSettlementAmount(BigDecimal.ZERO);
        }
        ticketRepository.save(ticket);
        log.info("Dispute {} applied: resolution={}, refund={}, toGym={}, stillPending={}, ticket={}, session={}",
                dispute.getId(), resolution, refund, toGym, stillPending, ticket.getId(),
                dispute.getSession() != null ? dispute.getSession().getId() : null);
    }

    private void applyToActiveTicket(Dispute dispute, DisputeResolution resolution, BigDecimal refund) {
        Ticket ticket = dispute.getTicket();
        Long gymId = ticket.getGymProfile().getId();
        BigDecimal previousPending = ticket.getSettlementAmount() == null
                ? BigDecimal.ZERO : ticket.getSettlementAmount();
        if (previousPending.signum() > 0) {
            walletService.reverseToHeldForTicket(gymId, ticket.getId(), previousPending);
        }

        if (refund.signum() > 0) {
            recordTicketRefund(dispute, refund);
            walletService.refundToCustomerForTicket(gymId, ticket.getCustomer(), ticket.getId(), refund);
            notificationDispatcher.refundCreditedToWallet(ticket.getCustomer(), refund, ticket.getId());
            promotions.reconcileEarnedPoints(ticket, ticket.remainingBasePaid());
        }
        ticket.setSettlementPendingAt(null);
        ticket.setSettlementAmount(BigDecimal.ZERO);
        boolean noFunds = settlementService.heldAmountOfTicket(ticket).signum() <= 0;
        boolean fullTicket = dispute.getSession() == null && noFunds
                && (resolution == DisputeResolution.REFUND_FULL || resolution == DisputeResolution.PENALTY);
        if (fullTicket) {
            ticketLifecycle.transition(ticket, TicketStatus.REFUNDED, "Hoàn toàn bộ vé do tranh chấp #" + dispute.getId());
            for (var session : sessions.findByTicket_IdOrderByDayIndexAsc(ticket.getId())) {
                if (session.getCheckedInAt() == null && session.getCheckedOutAt() == null
                        && (session.getStatus() == SessionStatus.SCHEDULED
                        || session.getStatus() == SessionStatus.PT_REBOOK_AVAILABLE)) {
                    addonService.cancelPending(session);
                    sessionLifecycle.transition(session, SessionStatus.CANCELLED, "Vé đã được hoàn do tranh chấp");
                }
            }
            promotions.release(ticket);
        } else if (noFunds && refund.signum() == 0) {
            ticket.setSettlementStatus(SettlementStatus.NONE);
        }
        if (fullTicket || refund.signum() > 0 && noFunds) {
            ticket.setSettlementStatus(SettlementStatus.REFUNDED);
        } else if (!noFunds) {
            ticket.setSettlementStatus(SettlementStatus.HELD);
        }
        ticketRepository.save(ticket);
    }

    private void recordTicketRefund(Dispute dispute, BigDecimal total) {
        Ticket ticket = dispute.getTicket();
        BigDecimal baseLimit = ticket.remainingBasePaid();
        if (dispute.getSession() != null && ticket.getPayableAmount() != null && ticket.getDayCount() > 0) {
            BigDecimal dayPrice = ticket.getPayableAmount().divide(BigDecimal.valueOf(ticket.getDayCount()),
                    0, RoundingMode.HALF_UP);
            baseLimit = baseLimit.min(dayPrice);
        }
        BigDecimal fromBase = total.min(baseLimit);
        if (fromBase.signum() > 0) {
            BigDecimal previous = ticket.getSessionRefundedAmount() == null
                    ? BigDecimal.ZERO : ticket.getSessionRefundedAmount();
            ticket.setSessionRefundedAmount(previous.add(fromBase));
        }
        BigDecimal remaining = total.subtract(fromBase);
        if (remaining.signum() == 0) return;
        var paidAddons = new ArrayList<com.fitmatch.entity.SessionPtAddon>();
        for (PtAddonStatus status : java.util.List.of(PtAddonStatus.APPLIED, PtAddonStatus.REFUNDED)) {
            if (dispute.getSession() == null) {
                paidAddons.addAll(addons.findBySession_Ticket_IdAndStatus(ticket.getId(), status));
            } else {
                paidAddons.addAll(addons.findBySession_IdAndStatus(dispute.getSession().getId(), status));
            }
        }
        for (var addon : paidAddons) {
            BigDecimal applied = addon.getAmount().subtract(addon.getRefundedAmount()).max(BigDecimal.ZERO).min(remaining);
            addon.setRefundedAmount(addon.getRefundedAmount().add(applied));
            remaining = remaining.subtract(applied);
            if (remaining.signum() == 0) return;
        }
        throw new BusinessException(ErrorCode.INVALID_STATE, "Số tiền tranh chấp vượt số dư còn lại của vé");
    }

    /**
     * Số đóng băng không được vượt tiền thật còn lại của vé (đã trả − đã hoàn
     * lẻ − phần vẫn nằm ở pending). Tranh chấp mở trước bản sửa
     * {@code heldAmountOfTicket} lưu frozenAmount tính cả các khoản đã hoàn lẻ,
     * nên áp nguyên số đó sẽ rút quá held và ví gym trả INSUFFICIENT_BALANCE.
     * Chỉ hạ xuống, không bao giờ nâng lên.
     */
    private BigDecimal capToTicketFunds(Dispute dispute, Ticket ticket) {
        BigDecimal frozen = dispute.getFrozenAmount() != null ? dispute.getFrozenAmount() : BigDecimal.ZERO;
        BigDecimal ticketFunds = settlementService.heldAmountOfTicket(ticket);
        if (ticketFunds == null || frozen.signum() <= 0) {
            return frozen;
        }
        BigDecimal stillPending = ticket.getSettlementAmount() != null
                ? ticket.getSettlementAmount() : BigDecimal.ZERO;
        BigDecimal cap = ticketFunds.subtract(stillPending).max(BigDecimal.ZERO);
        if (frozen.compareTo(cap) <= 0) {
            return frozen;
        }
        log.warn("Dispute {} frozenAmount {} exceeds ticket {} remaining funds {} - capping",
                dispute.getId(), frozen, ticket.getId(), cap);
        dispute.setFrozenAmount(cap);
        return cap;
    }
}
