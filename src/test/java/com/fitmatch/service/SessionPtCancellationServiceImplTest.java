package com.fitmatch.service;

import com.fitmatch.common.enums.*;
import com.fitmatch.dto.ticket.PtSessionCancellationRequest;
import com.fitmatch.entity.*;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.repository.*;
import com.fitmatch.service.impl.SessionPtCancellationServiceImpl;
import com.fitmatch.service.support.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.*;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SessionPtCancellationServiceImplTest {
    @Mock private SessionPtAddonService addonService;
    @Mock private SessionPtCancellationRepository cancellationRepository;
    @Mock private TrainingSessionRepository sessionRepository;
    @Mock private TicketRepository ticketRepository;
    @Mock private WalletService walletService;
    @Mock private PtDayRefundCalculator refundCalculator;
    @Mock private SessionLifecycle sessionLifecycle;
    @Mock private NotificationDispatcher notificationDispatcher;
    @Mock private PtProfileRepository ptProfileRepository;
    @Mock private PtSlotValidator ptSlotValidator;
    @Mock private jakarta.persistence.EntityManager entityManager;
    @Mock private LoyaltyService loyaltyService;
    @InjectMocks private SessionPtCancellationServiceImpl service;

    private TrainingSession session;
    private PtSessionCancellationRequest request;

    @BeforeEach
    void setup() {
        PtProfile pt = PtProfile.builder().id(11L).displayName("PT A")
                .user(User.builder().username("pt1").build()).build();
        Ticket ticket = Ticket.builder().id(22L).status(TicketStatus.ACTIVE)
                .customer(User.builder().username("customer1").build())
                .gymBranch(GymBranch.builder().id(33L).build())
                .dayCount(10).kind(TicketKind.PACKAGE).withPt(true)
                .settlementStatus(SettlementStatus.HELD)
                .expiresAt(LocalDateTime.now().plusDays(30)).build();
        LocalDateTime start = LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh")).plusHours(4);
        session = TrainingSession.builder().id(44L).ticket(ticket).gymBranch(ticket.getGymBranch())
                .sessionDate(start.toLocalDate()).ptSlotStart(start.toLocalTime())
                .ptSlotEnd(start.plusHours(1).toLocalTime()).ptProfile(pt)
                .status(SessionStatus.SCHEDULED).build();
        request = new PtSessionCancellationRequest();
        request.setReason("PT bận đột xuất");
        when(sessionRepository.findByIdAndPtProfile_User_Username(44L, "pt1")).thenReturn(Optional.of(session));
        when(sessionRepository.findByIdAndTicket_Customer_Username(44L, "customer1")).thenReturn(Optional.of(session));
        when(cancellationRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        doAnswer(i -> {
            TrainingSession s = i.getArgument(0);
            s.setStatus(i.getArgument(1));
            return null;
        }).when(sessionLifecycle).transition(any(), any(), anyString());
    }

    @Test
    void lateCancellationRestoresSameSessionWithoutWalletPayment() {
        var result = service.cancelByPt("pt1", 44L, request);
        assertThat(result.getStatus()).isEqualTo(PtCancellationStatus.CREDIT_RESTORED);
        assertThat(result.getLateCancellation()).isTrue();
        assertThat(result.getFormerPtProfileId()).isEqualTo(11L);
        assertThat(result.getReason()).isEqualTo(request.getReason());
        assertThat(result.getSessionDate()).isEqualTo(session.getSessionDate());
        assertThat(session.getStatus()).isEqualTo(SessionStatus.PT_REBOOK_AVAILABLE);
        assertThat(session.getPtProfile()).isNull();
        verifyNoInteractions(walletService, refundCalculator);
        verify(notificationDispatcher).sessionPtCreditRestored(any());
        verify(sessionRepository, never()).delete(any());
    }

    @Test
    void earlyCancellationRequiresAlternative() {
        session.setSessionDate(LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).plusDays(3));
        assertThatThrownBy(() -> service.cancelByPt("pt1", 44L, request)).isInstanceOf(BusinessException.class);
        verify(cancellationRepository, never()).save(any());
    }

    @Test
    void earlyCancellationKeepsVerifiedProposal() {
        session.setSessionDate(LocalDate.now().plusDays(3));
        request.setProposedDate(LocalDate.now().plusDays(4));
        request.setProposedSlotStart(LocalTime.of(10, 0));
        when(ptProfileRepository.lockById(11L)).thenReturn(Optional.of(session.getPtProfile()));
        var result = service.cancelByPt("pt1", 44L, request);
        assertThat(result.getLateCancellation()).isFalse();
        assertThat(result.getProposedDate()).isEqualTo(request.getProposedDate());
        verify(ptSlotValidator).resolveSlot(eq(11L), eq(33L), eq(request.getProposedDate()),
                eq(LocalTime.of(10, 0)), eq(44L), isNull());
    }

    @Test
    void proposalCannotUseDateAlreadyOccupiedBySameTicket() {
        session.setSessionDate(LocalDate.now().plusDays(3));
        request.setProposedDate(LocalDate.now().plusDays(4));
        request.setProposedSlotStart(LocalTime.of(10, 0));
        when(sessionRepository.existsByTicket_IdAndSessionDateAndStatusInAndIdNot(
                eq(22L), eq(request.getProposedDate()), any(), eq(44L))).thenReturn(true);
        assertThatThrownBy(() -> service.cancelByPt("pt1", 44L, request)).isInstanceOf(BusinessException.class);
        verify(cancellationRepository, never()).save(any());
    }

    @Test
    void cannotCancelAnotherTrainersSession() {
        assertThatThrownBy(() -> service.cancelByPt("pt2", 44L, request)).isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(walletService, cancellationRepository);
    }

    @Test
    void cancellationRechecksOwnershipAfterLock() {
        doAnswer(i -> { session.setPtProfile(null); return null; }).when(addonService).lockForMutation(session);
        assertThatThrownBy(() -> service.cancelByPt("pt1", 44L, request)).isInstanceOf(ResourceNotFoundException.class);
        verify(cancellationRepository, never()).save(any());
    }

    @Test
    void duplicateCancellationDoesNotRestoreTwice() {
        service.cancelByPt("pt1", 44L, request);
        assertThatThrownBy(() -> service.cancelByPt("pt1", 44L, request)).isInstanceOf(ResourceNotFoundException.class);
        verify(cancellationRepository, times(1)).save(any());
    }

    @Test
    void extensionRequiresReturnedSession() {
        assertThatThrownBy(() -> service.requestExtension("customer1", 44L, "Không đủ thời gian"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void extensionDecisionPreservesExpiredUnusedCredit() {
        session.setStatus(SessionStatus.PT_REBOOK_AVAILABLE);
        session.getTicket().setExpiresAt(LocalDateTime.now().minusDays(2));
        SessionPtCancellation c = SessionPtCancellation.builder().id(55L).trainingSession(session)
                .status(PtCancellationStatus.CREDIT_RESTORED).extensionStatus("PENDING").build();
        when(cancellationRepository.findById(55L)).thenReturn(Optional.of(c));
        var result = service.decideExtension(55L, true, 3, "Đủ điều kiện", "finance");
        assertThat(result.getExtensionStatus()).isEqualTo("APPROVED");
        assertThat(result.getTicketExpiresAt()).isAfter(LocalDateTime.now().plusDays(2));
        assertThat(session.getStatus()).isEqualTo(SessionStatus.PT_REBOOK_AVAILABLE);
        assertThatThrownBy(() -> service.decideExtension(55L, true, 3, "Lặp", "finance"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void cancelByPt_groupClassSession_throwsInvalidState() {
        session.setGroupClass(GroupClass.builder().id(88L).build());

        assertThatThrownBy(() -> service.cancelByPt("pt1", 44L, request))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
        verify(cancellationRepository, never()).save(any());
        verifyNoInteractions(walletService);
    }

    @Test
    void refund_pendingCustomer_refundsPtFeeAndReconcilesEarnedPoints() {
        Ticket ticket = session.getTicket();
        ticket.setGymProfile(GymProfile.builder().id(1L).build());
        ticket.setPayableAmount(new BigDecimal("1000000"));
        ticket.setPtRefundedAmount(BigDecimal.ZERO);
        SessionPtCancellation pending = SessionPtCancellation.builder()
                .id(66L).trainingSession(session).status(PtCancellationStatus.PENDING_CUSTOMER).build();
        when(cancellationRepository.findFirstByTrainingSession_IdAndStatusOrderByIdDesc(
                44L, PtCancellationStatus.PENDING_CUSTOMER)).thenReturn(Optional.of(pending));
        when(refundCalculator.refundForOneDay(ticket)).thenReturn(new BigDecimal("200000"));
        when(addonService.refundSession(session, BigDecimal.valueOf(100))).thenReturn(BigDecimal.ZERO);

        var res = service.refund("customer1", 44L);

        assertThat(res.getStatus()).isEqualTo(PtCancellationStatus.REFUNDED);
        assertThat(pending.getRefundAmount()).isEqualByComparingTo("200000");
        assertThat(ticket.getPtRefundedAmount()).isEqualByComparingTo("200000");
        verify(walletService).refundToCustomerForTicket(
                1L, ticket.getCustomer(), 22L, new BigDecimal("200000"));
        verify(loyaltyService).reconcileEarnedPoints(ticket, new BigDecimal("800000"));
        verify(sessionLifecycle).recordNote(eq(session), anyString());
    }
}
