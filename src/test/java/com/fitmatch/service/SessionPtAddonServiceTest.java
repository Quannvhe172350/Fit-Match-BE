package com.fitmatch.service;

import com.fitmatch.common.enums.*;
import com.fitmatch.entity.*;
import com.fitmatch.repository.*;
import com.fitmatch.service.support.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class) @MockitoSettings(strictness=Strictness.LENIENT)
class SessionPtAddonServiceTest {
    @Mock SessionPtAddonRepository addons;
    @Mock TrainingSessionRepository sessions;
    @Mock TicketRepository tickets;
    @Mock PaymentOrderRepository orders;
    @Mock PaymentTransactionRepository transactions;
    @Mock PtProfileRepository pts;
    @Mock PtSlotValidator slots;
    @Mock VietQrFactory qr;
    @Mock WalletService wallet;
    @Mock SessionLifecycle lifecycle;
    @Mock SessionCancelRefundCalculator refunds;
    @Mock EntityManager entityManager;
    @InjectMocks SessionPtAddonService service;
    TrainingSession session;
    PtProfile pt;
    SessionPtAddon addon;
    SessionPtAddonService.Request request = new SessionPtAddonService.Request(11L, LocalTime.of(8,0));

    @BeforeEach void setup() {
        var gym = GymProfile.builder().id(1L).active(true).verificationStatus(VerificationStatus.APPROVED).build();
        var ticket = Ticket.builder().id(10L).status(TicketStatus.ACTIVE).settlementStatus(SettlementStatus.HELD)
                .gymProfile(gym).gymBranch(GymBranch.builder().id(2L).gymProfile(gym).build())
                .customer(User.builder().id(3L).username("customer").build())
                .ticketType(TicketType.builder().ptSurchargePerDay(BigDecimal.valueOf(100000)).build())
                .payableAmount(BigDecimal.valueOf(500000)).dayCount(1).build();
        session = TrainingSession.builder().id(20L).ticket(ticket).gymBranch(ticket.getGymBranch())
                .sessionDate(LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).plusDays(3)).status(SessionStatus.SCHEDULED).build();
        pt = PtProfile.builder().id(11L).build();
        addon = SessionPtAddon.builder().id(30L).session(session).ptProfile(pt).sessionDate(session.getSessionDate())
                .slotStart(LocalTime.of(8,0)).slotEnd(LocalTime.of(9,0)).amount(BigDecimal.valueOf(100000))
                .status(PtAddonStatus.PENDING_PAYMENT).holdExpiresAt(LocalDateTime.now().plusMinutes(15)).idempotencyKey("key").build();
        when(sessions.findByIdAndTicket_Customer_Username(20L,"customer")).thenReturn(Optional.of(session));
        when(tickets.lockById(10L)).thenReturn(Optional.of(ticket));
        when(pts.lockById(11L)).thenReturn(Optional.of(pt)); when(pts.findById(11L)).thenReturn(Optional.of(pt));
        when(slots.resolveSlot(any(),any(),any(),any(),any(),any())).thenReturn(
                new PtSlotValidator.ResolvedSlot(null,LocalTime.of(8,0),LocalTime.of(9,0),List.of()));
        when(addons.saveAndFlush(any())).thenAnswer(i -> { SessionPtAddon a=i.getArgument(0); a.setId(30L); return a; });
        when(addons.findById(30L)).thenReturn(Optional.of(addon));
    }
    @Test void createOnlyHoldsPtAndPreservesOriginalBookingAndPrice() {
        service.create("customer",20L,request,"key",BigDecimal.valueOf(100000));
        assertThat(session.getPtProfile()).isNull(); assertThat(session.isPtAddonPaid()).isFalse();
        assertThat(session.getTicket().isWithPt()).isFalse();
        assertThat(session.getTicket().getPayableAmount()).isEqualByComparingTo("500000");
        var order = ArgumentCaptor.forClass(PaymentOrder.class);
        verify(orders).saveAndFlush(order.capture());
        assertThat(order.getValue().getTicket()).isNull(); assertThat(order.getValue().getPtAddon()).isNotNull();
        verifyNoInteractions(wallet);
    }
    @Test void identicalRetryReturnsExistingRequestWithoutAnotherOrder() {
        when(addons.findBySession_IdAndIdempotencyKey(20L,"key")).thenReturn(Optional.of(addon));
        assertThat(service.create("customer",20L,request,"key",BigDecimal.ONE).id()).isEqualTo(30L);
        verify(orders,never()).saveAndFlush(any());
    }
    @Test void changedPayloadForSameKeyIsRejected() {
        when(addons.findBySession_IdAndIdempotencyKey(20L,"key")).thenReturn(Optional.of(addon));
        assertThatThrownBy(() -> service.create("customer",20L,
                new SessionPtAddonService.Request(12L,request.slotStart()),"key",BigDecimal.valueOf(100000)))
                .hasMessageContaining("Idempotency");
    }
    @Test void changedQuoteMustBeConfirmedBeforeCreatingPayment() {
        assertThatThrownBy(() -> service.create("customer",20L,request,"key",BigDecimal.ONE)).hasMessageContaining("Giá PT");
        verifyNoInteractions(orders,wallet);
    }
    @Test void paymentAppliesExactlyOnce() {
        PaymentOrder order=PaymentOrder.builder().ptAddon(addon).amount(addon.getAmount()).build();
        assertThat(service.applyPaid(order)).isTrue(); assertThat(service.applyPaid(order)).isTrue();
        assertThat(session.getPtProfile()).isEqualTo(pt); assertThat(session.isPtAddonPaid()).isTrue();
        assertThat(addon.getStatus()).isEqualTo(PtAddonStatus.APPLIED);
        verify(wallet,times(1)).holdForTicket(1L,10L,addon.getAmount());
    }
    @Test void lateMoneyNeverAssignsPt() {
        addon.setHoldExpiresAt(LocalDateTime.now().minusMinutes(1));
        assertThat(service.applyPaid(PaymentOrder.builder().ptAddon(addon).build())).isFalse();
        assertThat(session.getPtProfile()).isNull(); assertThat(session.getStatus()).isEqualTo(SessionStatus.SCHEDULED);
        verifyNoInteractions(wallet);
    }
    @Test void cancelledBookingCannotReceivePaidPt() {
        session.setStatus(SessionStatus.CANCELLED_BY_CUSTOMER);
        assertThat(service.applyPaid(PaymentOrder.builder().ptAddon(addon).build())).isFalse();
        assertThat(session.getPtProfile()).isNull(); verifyNoInteractions(wallet);
    }
    @Test void ptBecomingUnavailableLeavesBookingIntactAndRequiresReconciliation() {
        when(slots.resolveSlot(any(),any(),any(),any(),any(),any())).thenThrow(
                new com.fitmatch.exception.BusinessException(ErrorCode.INVALID_STATE,"PT unavailable"));
        assertThat(service.applyPaid(PaymentOrder.builder().ptAddon(addon).build())).isFalse();
        assertThat(session.getStatus()).isEqualTo(SessionStatus.SCHEDULED); assertThat(session.getPtProfile()).isNull();
        verifyNoInteractions(wallet);
    }
    @Test void refundIsCappedToAddonFundsAndCannotRunTwice() {
        addon.setStatus(PtAddonStatus.APPLIED); session.setPtAddonPaid(true);
        when(addons.findBySession_IdAndStatus(20L,PtAddonStatus.APPLIED)).thenAnswer(i ->
                addon.getStatus()==PtAddonStatus.APPLIED ? List.of(addon) : List.of());
        assertThat(service.refundSession(session,BigDecimal.valueOf(50))).isEqualByComparingTo("50000");
        assertThat(service.refundSession(session,BigDecimal.valueOf(50))).isEqualByComparingTo("0");
        assertThat(session.isPtAddonPaid()).isFalse();
        verify(wallet,times(1)).refundToCustomerForTicket(1L,session.getTicket().getCustomer(),10L,BigDecimal.valueOf(50000));
    }
    @Test void foreignCustomerCannotAccessAddon() {
        assertThatThrownBy(() -> service.get("another",30L)).isInstanceOf(com.fitmatch.exception.ResourceNotFoundException.class);
        verifyNoInteractions(wallet);
    }
    @Test void expiredPaymentStillAppearsWhileFinanceNeedsToReconcileIt() {
        addon.setStatus(PtAddonStatus.EXPIRED);
        when(addons.findBySession_IdOrderByIdDesc(20L)).thenReturn(List.of(addon));
        when(orders.findByPtAddon_Id(30L)).thenReturn(Optional.of(PaymentOrder.builder()
                .id(40L).ptAddon(addon).amount(addon.getAmount()).status(PaymentStatus.EXPIRED).build()));
        when(transactions.existsByPaymentOrder_IdAndReconStatus(40L,ReconStatus.NEEDS_REVIEW)).thenReturn(true);
        assertThat(service.list("customer",20L).getFirst().paymentNeedsReview()).isTrue();
        assertThat(session.getStatus()).isEqualTo(SessionStatus.SCHEDULED);
        assertThat(session.getPtProfile()).isNull();
    }
}
