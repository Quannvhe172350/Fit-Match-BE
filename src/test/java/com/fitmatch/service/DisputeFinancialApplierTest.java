package com.fitmatch.service;

import com.fitmatch.common.enums.DisputeResolution;
import com.fitmatch.common.enums.SettlementStatus;
import com.fitmatch.entity.Dispute;
import com.fitmatch.entity.GymProfile;
import com.fitmatch.entity.Ticket;
import com.fitmatch.entity.User;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.repository.TicketRepository;
import com.fitmatch.service.support.DisputeFinancialApplier;
import com.fitmatch.service.support.NotificationDispatcher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * UC-067: mọi kết cục thao tác trên phần ĐANG ĐÓNG BĂNG (frozenAmount).
 * Bất biến: refund + phần về gym = frozenAmount, không đồng nào bốc hơi.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DisputeFinancialApplierTest {

    private static final Long TICKET_ID = 10L;
    private static final Long GYM_ID = 1L;

    @Mock private WalletService walletService;
    @Mock private SettlementService settlementService;
    @Mock private TicketRepository ticketRepository;
    @Mock private NotificationDispatcher notificationDispatcher;
    @Mock private com.fitmatch.repository.TrainingSessionRepository sessions;
    @Mock private com.fitmatch.repository.SessionPtAddonRepository addons;
    @Mock private com.fitmatch.service.support.TicketLifecycle ticketLifecycle;
    @Mock private com.fitmatch.service.support.SessionLifecycle sessionLifecycle;
    @Mock private SessionPtAddonService addonService;
    @Mock private com.fitmatch.service.support.TicketPromotionReleaser promotions;
    @InjectMocks private DisputeFinancialApplier applier;

    @Test
    void refundForOneSession_keepsOtherNineDaysInEscrow() {
        Ticket ticket = ticket(SettlementStatus.DISPUTED);
        ticket.setStatus(com.fitmatch.common.enums.TicketStatus.ACTIVE);
        Dispute dispute = dispute(ticket, BigDecimal.valueOf(100_000));
        dispute.setSession(com.fitmatch.entity.TrainingSession.builder().id(21L).build());
        org.mockito.Mockito.when(settlementService.heldAmountOfTicket(ticket))
                .thenAnswer(invocation -> ticket.remainingBasePaid());

        applier.apply(dispute, DisputeResolution.REFUND_FULL, null);

        assertThat(ticket.getStatus()).isEqualTo(com.fitmatch.common.enums.TicketStatus.ACTIVE);
        assertThat(ticket.getSettlementStatus()).isEqualTo(SettlementStatus.HELD);
        assertThat(ticket.getSessionRefundedAmount()).isEqualByComparingTo("100000");
        assertThat(ticket.remainingBasePaid()).isEqualByComparingTo("900000");
        verify(walletService).refundToCustomerForTicket(GYM_ID, ticket.getCustomer(), TICKET_ID,
                BigDecimal.valueOf(100_000));
        verify(walletService, never()).moveToPendingForTicket(any(), any(), any());
    }

    @Test
    void fullActiveTicketRefund_cancelsFutureSessionAndRestoresPromotions() {
        Ticket ticket = ticket(SettlementStatus.DISPUTED);
        ticket.setStatus(com.fitmatch.common.enums.TicketStatus.ACTIVE);
        var booked = com.fitmatch.entity.TrainingSession.builder().id(21L)
                .status(com.fitmatch.common.enums.SessionStatus.SCHEDULED).build();
        org.mockito.Mockito.when(sessions.findByTicket_IdOrderByDayIndexAsc(TICKET_ID))
                .thenReturn(java.util.List.of(booked));
        org.mockito.Mockito.when(settlementService.heldAmountOfTicket(ticket))
                .thenAnswer(invocation -> ticket.remainingBasePaid());

        applier.apply(dispute(ticket, BigDecimal.valueOf(1_000_000)), DisputeResolution.REFUND_FULL, null);

        assertThat(ticket.getSettlementStatus()).isEqualTo(SettlementStatus.REFUNDED);
        assertThat(ticket.remainingBasePaid()).isZero();
        verify(ticketLifecycle).transition(eq(ticket), eq(com.fitmatch.common.enums.TicketStatus.REFUNDED), any());
        verify(addonService).cancelPending(booked);
        verify(sessionLifecycle).transition(eq(booked), eq(com.fitmatch.common.enums.SessionStatus.CANCELLED), any());
        verify(promotions).release(ticket);
    }

    private Ticket ticket(SettlementStatus settlement) {
        return Ticket.builder()
                .id(TICKET_ID)
                .customer(User.builder().id(9L).username("customer1").build())
                .gymProfile(GymProfile.builder().id(GYM_ID).gymName("Gym A").build())
                .dayCount(10)
                .payableAmount(BigDecimal.valueOf(1_000_000))
                .settlementStatus(settlement)
                .build();
    }

    private Dispute dispute(Ticket t, BigDecimal frozen) {
        return Dispute.builder().id(1L).ticket(t).frozenAmount(frozen).build();
    }

    /**
     * Tranh chấp mở trước bản sửa heldAmountOfTicket: frozenAmount tính cả phần
     * đã hoàn lẻ. Áp nguyên số đó là rút quá held -> INSUFFICIENT_BALANCE.
     */
    @Test
    void frozenAboveTicketFunds_isCappedToWhatIsReallyHeld() {
        Ticket t = ticket(SettlementStatus.DISPUTED);
        t.setSettlementAmount(BigDecimal.ZERO);
        Dispute d = dispute(t, BigDecimal.valueOf(1_000_000));
        org.mockito.Mockito.when(settlementService.heldAmountOfTicket(t)).thenReturn(BigDecimal.valueOf(850_000));

        applier.apply(d, DisputeResolution.REFUND_FULL, null);

        verify(walletService).refundToCustomerForTicket(eq(GYM_ID), any(), eq(TICKET_ID),
                eq(BigDecimal.valueOf(850_000)));
        assertThat(d.getFrozenAmount()).isEqualByComparingTo(BigDecimal.valueOf(850_000));
    }

    @Test
    void refundFull_returnsEverythingToCustomer() {
        Ticket t = ticket(SettlementStatus.DISPUTED);

        applier.apply(dispute(t, BigDecimal.valueOf(1_000_000)), DisputeResolution.REFUND_FULL, null);

        verify(walletService).refundToCustomerForTicket(eq(GYM_ID), any(), eq(TICKET_ID),
                eq(BigDecimal.valueOf(1_000_000)));
        verify(walletService, never()).moveToPendingForTicket(any(), any(), any());
        assertThat(t.getSettlementStatus()).isEqualTo(SettlementStatus.REFUNDED);
    }

    @Test
    void releaseToGym_movesEverythingToPending() {
        Ticket t = ticket(SettlementStatus.DISPUTED);

        applier.apply(dispute(t, BigDecimal.valueOf(1_000_000)), DisputeResolution.RELEASE_TO_GYM, null);

        verify(walletService).moveToPendingForTicket(GYM_ID, TICKET_ID, BigDecimal.valueOf(1_000_000));
        verify(walletService, never()).refundToCustomerForTicket(any(), any(), any(), any());
        assertThat(t.getSettlementStatus()).isEqualTo(SettlementStatus.PENDING_RELEASE);
    }

    @Test
    void split_conservesMoney() {
        Ticket t = ticket(SettlementStatus.DISPUTED);

        applier.apply(dispute(t, BigDecimal.valueOf(1_000_000)), DisputeResolution.SPLIT,
                BigDecimal.valueOf(400_000));

        verify(walletService).refundToCustomerForTicket(eq(GYM_ID), any(), eq(TICKET_ID),
                eq(BigDecimal.valueOf(400_000)));
        verify(walletService).moveToPendingForTicket(GYM_ID, TICKET_ID, BigDecimal.valueOf(600_000));
    }

    @Test
    void split_refundAboveFrozen_isRejected() {
        Ticket t = ticket(SettlementStatus.DISPUTED);

        assertThatThrownBy(() -> applier.apply(dispute(t, BigDecimal.valueOf(1_000_000)),
                DisputeResolution.SPLIT, BigDecimal.valueOf(2_000_000)))
                .isInstanceOf(BusinessException.class);
        verify(walletService, never()).refundToCustomerForTicket(any(), any(), any(), any());
    }

    /**
     * Câu 34: tranh chấp cấp buổi chỉ đóng băng giá trị một ngày, nên hoàn toàn
     * bộ ở đây cũng chỉ là 1/10 vé — phần còn lại của vé không bị đụng.
     */
    @Test
    void sessionLevelDispute_onlyTouchesOneDayValue() {
        Ticket t = ticket(SettlementStatus.DISPUTED);
        Dispute d = dispute(t, BigDecimal.valueOf(100_000));
        d.setSession(com.fitmatch.entity.TrainingSession.builder().id(21L).build());

        applier.apply(d, DisputeResolution.REFUND_FULL, null);

        assertThat(t.getSessionRefundedAmount()).isEqualByComparingTo("100000");
        verify(walletService).refundToCustomerForTicket(eq(GYM_ID), any(), eq(TICKET_ID),
                eq(BigDecimal.valueOf(100_000)));
    }

    /**
     * D-18: tranh chấp cấp buổi trên vé đang chờ giải ngân. 900k không bị tranh
     * chấp vẫn nằm ở pending (settlementAmount đang giữ con số đó); hoàn 100k cho
     * khách KHÔNG được biến vé thành REFUNDED — làm vậy là bỏ rơi 900k: vé rời
     * PENDING_RELEASE nên job giải ngân không bao giờ quét tới nữa.
     */
    @Test
    void sessionLevelDispute_refund_keepsUntouchedPendingReleasable() {
        Ticket t = ticket(SettlementStatus.DISPUTED);
        t.setSettlementAmount(BigDecimal.valueOf(900_000));
        java.time.LocalDateTime pendingAt = java.time.LocalDateTime.now().minusDays(2);
        t.setSettlementPendingAt(pendingAt);

        applier.apply(dispute(t, BigDecimal.valueOf(100_000)), DisputeResolution.REFUND_FULL, null);

        verify(walletService).refundToCustomerForTicket(eq(GYM_ID), any(), eq(TICKET_ID),
                eq(BigDecimal.valueOf(100_000)));
        verify(walletService, never()).moveToPendingForTicket(any(), any(), any());
        assertThat(t.getSettlementStatus()).isEqualTo(SettlementStatus.PENDING_RELEASE);
        assertThat(t.getSettlementAmount()).isEqualByComparingTo(BigDecimal.valueOf(900_000));
        // Mốc neo giữ nguyên: hạn giữ tiền và hạn khiếu nại đếm từ lần kết toán
        // đầu, gym không bị dời hạn thêm một chu kỳ vì tranh chấp đã xử xong.
        assertThat(t.getSettlementPendingAt()).isEqualTo(pendingAt);
    }

    /** Xử cho gym thắng: phần đóng băng nhập lại vào phần dư, cả vé chờ giải ngân. */
    @Test
    void sessionLevelDispute_releaseToGym_addsBackToRemainder() {
        Ticket t = ticket(SettlementStatus.DISPUTED);
        t.setSettlementAmount(BigDecimal.valueOf(900_000));
        t.setSettlementPendingAt(java.time.LocalDateTime.now().minusDays(2));

        applier.apply(dispute(t, BigDecimal.valueOf(100_000)), DisputeResolution.RELEASE_TO_GYM, null);

        verify(walletService).moveToPendingForTicket(GYM_ID, TICKET_ID, BigDecimal.valueOf(100_000));
        assertThat(t.getSettlementStatus()).isEqualTo(SettlementStatus.PENDING_RELEASE);
        assertThat(t.getSettlementAmount()).isEqualByComparingTo(BigDecimal.valueOf(1_000_000));
    }

    /** Tranh chấp cấp vé (không còn phần dư) hoàn toàn bộ -> vé REFUNDED, sạch sổ. */
    @Test
    void ticketLevelDispute_refundFull_leavesNothingPending() {
        Ticket t = ticket(SettlementStatus.DISPUTED);
        t.setSettlementAmount(BigDecimal.ZERO);

        applier.apply(dispute(t, BigDecimal.valueOf(1_000_000)), DisputeResolution.REFUND_FULL, null);

        assertThat(t.getSettlementStatus()).isEqualTo(SettlementStatus.REFUNDED);
        assertThat(t.getSettlementAmount()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    /** P1-5: tiền đã giải ngân xong thì không tự đòi lại được — cần thu hồi thủ công. */
    @Test
    void refundAfterRelease_isRejectedInsteadOfSilentlyFailing() {
        Ticket t = ticket(SettlementStatus.RELEASED);

        assertThatThrownBy(() -> applier.apply(dispute(t, BigDecimal.ZERO),
                DisputeResolution.REFUND_FULL, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("thu hồi thủ công");
    }

    /** NO_ACTION trên tiền đã kết toán: giữ nguyên trạng thái, không đè RELEASED. */
    @Test
    void noActionAfterRelease_keepsSettledStatus() {
        Ticket t = ticket(SettlementStatus.RELEASED);

        applier.apply(dispute(t, BigDecimal.ZERO), DisputeResolution.NO_ACTION, null);

        assertThat(t.getSettlementStatus()).isEqualTo(SettlementStatus.RELEASED);
    }

    /** Vé miễn phí (điểm/voucher phủ hết): chỉ ghi nhận quyết định, không có tiền. */
    @Test
    void freeTicket_recordsDecisionWithoutMoney() {
        Ticket t = ticket(SettlementStatus.NONE);

        applier.apply(dispute(t, BigDecimal.ZERO), DisputeResolution.NO_ACTION, null);

        assertThat(t.getSettlementStatus()).isEqualTo(SettlementStatus.NONE);
        verify(walletService, never()).refundToCustomerForTicket(any(), any(), any(), any());
    }

    @Test
    void sessionLevelDispute_spillsOverToPaidSessionAddon() {
        Ticket t = ticket(SettlementStatus.DISPUTED);
        t.setStatus(com.fitmatch.common.enums.TicketStatus.ACTIVE);
        var session = com.fitmatch.entity.TrainingSession.builder().id(21L).build();
        Dispute d = dispute(t, BigDecimal.valueOf(250_000));
        d.setSession(session);
        var addon = com.fitmatch.entity.SessionPtAddon.builder()
                .id(88L).session(session)
                .status(com.fitmatch.common.enums.PtAddonStatus.APPLIED)
                .amount(BigDecimal.valueOf(150_000))
                .refundedAmount(BigDecimal.ZERO)
                .build();
        org.mockito.Mockito.when(addons.findBySession_IdAndStatus(21L, com.fitmatch.common.enums.PtAddonStatus.APPLIED))
                .thenReturn(java.util.List.of(addon));
        org.mockito.Mockito.when(addons.findBySession_IdAndStatus(21L, com.fitmatch.common.enums.PtAddonStatus.REFUNDED))
                .thenReturn(java.util.List.of());
        org.mockito.Mockito.when(settlementService.heldAmountOfTicket(t))
                .thenAnswer(inv -> t.remainingBasePaid().add(addon.getAmount().subtract(addon.getRefundedAmount())));

        applier.apply(d, DisputeResolution.REFUND_FULL, null);

        assertThat(t.getSessionRefundedAmount()).isEqualByComparingTo("100000");
        assertThat(addon.getRefundedAmount()).isEqualByComparingTo("150000");
        assertThat(t.getSettlementStatus()).isEqualTo(SettlementStatus.HELD);
        verify(walletService).refundToCustomerForTicket(eq(GYM_ID), any(), eq(TICKET_ID),
                eq(BigDecimal.valueOf(250_000)));
    }

    @Test
    void sessionLevelDispute_exceedingBaseAndAddons_throwsInvalidState() {
        Ticket t = ticket(SettlementStatus.DISPUTED);
        t.setStatus(com.fitmatch.common.enums.TicketStatus.ACTIVE);
        Dispute d = dispute(t, BigDecimal.valueOf(250_000));
        d.setSession(com.fitmatch.entity.TrainingSession.builder().id(21L).build());
        org.mockito.Mockito.when(addons.findBySession_IdAndStatus(eq(21L), any()))
                .thenReturn(java.util.List.of());
        org.mockito.Mockito.when(settlementService.heldAmountOfTicket(t))
                .thenReturn(BigDecimal.valueOf(500_000));

        assertThatThrownBy(() -> applier.apply(d, DisputeResolution.REFUND_FULL, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("vượt số dư");
    }

    @Test
    void applyToActiveTicket_releaseToGym_keepsTicketActiveAndHeld() {
        Ticket t = ticket(SettlementStatus.DISPUTED);
        t.setStatus(com.fitmatch.common.enums.TicketStatus.ACTIVE);
        t.setSettlementAmount(BigDecimal.valueOf(200_000));
        t.setSettlementPendingAt(java.time.LocalDateTime.now().minusDays(1));
        org.mockito.Mockito.when(settlementService.heldAmountOfTicket(t)).thenReturn(t.remainingBasePaid());

        applier.apply(dispute(t, BigDecimal.valueOf(800_000)), DisputeResolution.RELEASE_TO_GYM, null);

        verify(walletService).reverseToHeldForTicket(GYM_ID, TICKET_ID, BigDecimal.valueOf(200_000));
        verify(walletService, never()).refundToCustomerForTicket(any(), any(), any(), any());
        verify(walletService, never()).moveToPendingForTicket(any(), any(), any());
        assertThat(t.getStatus()).isEqualTo(com.fitmatch.common.enums.TicketStatus.ACTIVE);
        assertThat(t.getSettlementStatus()).isEqualTo(SettlementStatus.HELD);
        assertThat(t.getSettlementAmount()).isZero();
        assertThat(t.getSettlementPendingAt()).isNull();
    }

    @Test
    void applyToActiveTicket_split_refundsCustomerAndLeavesRemainderHeld() {
        Ticket t = ticket(SettlementStatus.DISPUTED);
        t.setStatus(com.fitmatch.common.enums.TicketStatus.ACTIVE);
        org.mockito.Mockito.when(settlementService.heldAmountOfTicket(t))
                .thenAnswer(inv -> t.remainingBasePaid());

        applier.apply(dispute(t, BigDecimal.valueOf(1_000_000)), DisputeResolution.SPLIT,
                BigDecimal.valueOf(400_000));

        verify(walletService).refundToCustomerForTicket(eq(GYM_ID), any(), eq(TICKET_ID),
                eq(BigDecimal.valueOf(400_000)));
        verify(walletService, never()).moveToPendingForTicket(any(), any(), any());
        verify(promotions).reconcileEarnedPoints(t, BigDecimal.valueOf(600_000));
        assertThat(t.getSessionRefundedAmount()).isEqualByComparingTo("400000");
        assertThat(t.getStatus()).isEqualTo(com.fitmatch.common.enums.TicketStatus.ACTIVE);
        assertThat(t.getSettlementStatus()).isEqualTo(SettlementStatus.HELD);
    }
}
