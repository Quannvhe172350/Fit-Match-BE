package com.fitmatch.service;

import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.common.enums.TicketKind;
import com.fitmatch.common.enums.TicketStatus;
import com.fitmatch.common.enums.VerificationStatus;
import com.fitmatch.dto.ticket.ScheduleTicketRequest;
import com.fitmatch.dto.ticket.TicketResponse;
import com.fitmatch.dto.ticket.UpdateSessionPtRequest;
import com.fitmatch.entity.GymBranch;
import com.fitmatch.entity.GymProfile;
import com.fitmatch.entity.PtProfile;
import com.fitmatch.entity.Ticket;
import com.fitmatch.entity.TicketType;
import com.fitmatch.entity.TrainingSession;
import com.fitmatch.entity.User;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.repository.PtProfileRepository;
import com.fitmatch.repository.TicketRepository;
import com.fitmatch.repository.TrainingSessionRepository;
import com.fitmatch.service.impl.TicketSchedulingServiceImpl;
import com.fitmatch.service.support.NotificationDispatcher;
import com.fitmatch.service.support.PackageDayGenerator;
import com.fitmatch.service.support.PtSlotValidator;
import com.fitmatch.service.support.SessionLifecycle;
import com.fitmatch.service.support.SessionSchedulingValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Đặt lịch, dời ngày, gán PT và check-in. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TicketSchedulingServiceImplTest {

    @Test
    void returnedPackagePtSessionCanBeRebookedWithoutBuyingAnotherDay() {
        Ticket t = ticket(TicketKind.PACKAGE, 10, true);
        t.setSettlementStatus(com.fitmatch.common.enums.SettlementStatus.HELD);
        t.setExpiresAt(java.time.LocalDateTime.now().plusDays(20));
        TrainingSession s = TrainingSession.builder().id(700L).ticket(t).gymBranch(branch)
                .dayIndex(3).sessionDate(LocalDate.now().minusDays(1))
                .status(SessionStatus.PT_REBOOK_AVAILABLE).build();
        when(sessionRepository.findByIdAndTicket_Customer_Username(700L, USERNAME)).thenReturn(Optional.of(s));
        var req = new com.fitmatch.dto.ticket.RebookPtSessionRequest();
        req.setDate(LocalDate.now().plusDays(3));
        req.setPtId(PT_ID);
        req.setSlotStart(SLOT);
        service.rebookPt(USERNAME, 700L, req);
        assertThat(s.getDayIndex()).isEqualTo(3);
        assertThat(s.getSessionDate()).isEqualTo(req.getDate());
        assertThat(s.getPtProfile().getId()).isEqualTo(PT_ID);
        verify(sessionLifecycle).transition(s, SessionStatus.SCHEDULED, "Khách đặt bù lượt PT bị hủy");
        verify(ptCancellationService).markReplaced(700L);
        verify(sessionRepository).save(s);
        verify(ticketRepository, never()).save(any());
    }

    @Test
    void cannotRebookReturnedCreditWhileRefundIsPending() {
        Ticket t = ticket(TicketKind.PACKAGE, 10, true);
        t.setSettlementStatus(com.fitmatch.common.enums.SettlementStatus.REFUND_PENDING);
        TrainingSession s = TrainingSession.builder().id(700L).ticket(t)
                .status(SessionStatus.PT_REBOOK_AVAILABLE).build();
        when(sessionRepository.findByIdAndTicket_Customer_Username(700L, USERNAME)).thenReturn(Optional.of(s));
        assertThatThrownBy(() -> service.rebookPt(USERNAME, 700L, new com.fitmatch.dto.ticket.RebookPtSessionRequest()))
                .isInstanceOf(BusinessException.class);
        verify(ptCancellationService, never()).markReplaced(any());
    }

    private static final String USERNAME = "customer1";
    private static final Long TICKET_ID = 100L;
    private static final Long PT_ID = 11L;
    private static final LocalTime SLOT = LocalTime.of(18, 0);

    @Mock private TicketRepository ticketRepository;
    @Mock private com.fitmatch.repository.TicketTypeRepository ticketTypeRepository;
    @Mock private TrainingSessionRepository sessionRepository;
    @Mock private PtProfileRepository ptProfileRepository;
    @Mock private SessionSchedulingValidator schedulingValidator;
    @Mock private com.fitmatch.service.support.BranchCapacityValidator capacityValidator;
    @Mock private PtSlotValidator ptSlotValidator;
    @Spy private PackageDayGenerator packageDayGenerator = new PackageDayGenerator();
    @Mock private SessionLifecycle sessionLifecycle;
    @Mock private NotificationDispatcher notificationDispatcher;
    @Mock private com.fitmatch.service.SessionPtCancellationService ptCancellationService;
    @Mock private LoyaltyService loyaltyService;
    @Mock private WalletService walletService;
    @Mock private GroupClassService groupClasses;
    @Mock private com.fitmatch.service.support.TicketLifecycle ticketLifecycle;
    @Mock private SettlementService settlementService;
    @Mock private com.fitmatch.service.support.SessionCancelRefundCalculator cancelRefundCalculator;
    @InjectMocks private TicketSchedulingServiceImpl service;
    @Mock private SessionPtAddonService addonService;

    @Test
    void groupSeatCanBeCancelledWithGymPolicyRefund() {
        Ticket ticket = ticket(TicketKind.DAY, 1, true);
        ticket.setSettlementStatus(com.fitmatch.common.enums.SettlementStatus.HELD);
        TrainingSession session = session(ticket, LocalDate.now().plusDays(2), null);
        session.setGroupClass(com.fitmatch.entity.GroupClass.builder().id(83L)
                .classDate(session.getSessionDate()).startTime(SLOT)
                .state(com.fitmatch.entity.GroupClass.State.OPEN).build());
        session.setPtSlotStart(SLOT);
        stubGymPolicyRefund(session, 48);
        var result = service.cancelQuote(USERNAME, session.getId());
        assertThat(result.isCancellable()).isTrue();
        assertThat(result.getRefundAmount()).isEqualByComparingTo("1000000");

        service.cancel(USERNAME, session.getId(), "Tôi bận");

        assertThat(session.getCancelRefundAmount()).isEqualByComparingTo("1000000");
        var order = org.mockito.Mockito.inOrder(groupClasses, addonService, walletService, ticketLifecycle);
        order.verify(groupClasses).lockForSeatCancellation(83L);
        order.verify(addonService).lockForMutation(session);
        order.verify(walletService).refundToCustomerForTicket(1L, ticket.getCustomer(), ticket.getId(), BigDecimal.valueOf(1_000_000));
        order.verify(ticketLifecycle).transition(ticket, TicketStatus.REFUNDED, "Khách đã hủy suất lớp nhóm");
        assertThat(ticket.getSettlementStatus()).isEqualTo(com.fitmatch.common.enums.SettlementStatus.REFUNDED);
        verify(settlementService, never()).settleTicketAfterFulfillment(any(), any());
    }

    @Test
    void groupSeatPartialRefundUsesTheRemainingPaymentForSettlement() {
        Ticket ticket = ticket(TicketKind.DAY, 1, true);
        ticket.setSettlementStatus(com.fitmatch.common.enums.SettlementStatus.HELD);
        TrainingSession session = session(ticket, LocalDate.now().plusDays(1), null);
        session.setGroupClass(com.fitmatch.entity.GroupClass.builder().id(83L)
                .classDate(session.getSessionDate()).startTime(SLOT)
                .state(com.fitmatch.entity.GroupClass.State.OPEN).build());
        session.setPtSlotStart(SLOT);
        stubGymPolicyRefund(session, 18);

        var result = service.cancel(USERNAME, session.getId(), null);

        assertThat(result.getRefundAmount()).isEqualByComparingTo("500000");
        assertThat(ticket.getSessionRefundedAmount()).isEqualByComparingTo("500000");
        verify(walletService).refundToCustomerForTicket(1L, ticket.getCustomer(), ticket.getId(), BigDecimal.valueOf(500_000));
        verify(ticketLifecycle).transition(ticket, TicketStatus.USED_UP, "Khách đã hủy suất lớp nhóm");
        verify(settlementService).settleTicketAfterFulfillment(ticket, "Khách đã hủy suất lớp nhóm");
    }

    @Test
    void groupSeatAwaitingAutomaticCancellationKeepsTheFullRefundPath() {
        Ticket ticket = ticket(TicketKind.DAY, 1, true);
        ticket.setSettlementStatus(com.fitmatch.common.enums.SettlementStatus.HELD);
        TrainingSession session = session(ticket, LocalDate.now().plusDays(1), null);
        session.setGroupClass(com.fitmatch.entity.GroupClass.builder().id(83L)
                .classDate(session.getSessionDate()).startTime(SLOT)
                .state(com.fitmatch.entity.GroupClass.State.OPEN).build());
        when(groupClasses.isAwaitingMinimumEnrollmentCancellation(any(), any())).thenReturn(true);

        assertThatThrownBy(() -> service.cancel(USERNAME, session.getId(), null))
                .isInstanceOf(BusinessException.class).hasMessageContaining("Hệ thống sẽ tự hủy lớp");
        verify(walletService, never()).refundToCustomerForTicket(any(), any(), any(), any());
    }

    private void stubGymPolicyRefund(TrainingSession session, int hoursAhead) {
        var calculator = new com.fitmatch.service.support.SessionCancelRefundCalculator(
                org.mockito.Mockito.mock(com.fitmatch.repository.GymPolicyRepository.class));
        var asOf = session.getSessionDate().atTime(session.getPtSlotStart()).minusHours(hoursAhead);
        when(cancelRefundCalculator.quote(session)).thenAnswer(invocation -> calculator.quote(session, asOf));
        when(cancelRefundCalculator.tiersFor(session.getTicket())).thenAnswer(invocation -> calculator.tiersFor(session.getTicket()));
    }

    private GymBranch branch;

    @BeforeEach
    void setUp() {
        GymProfile gym = GymProfile.builder()
                .id(1L).gymName("Gym A")
                .verificationStatus(VerificationStatus.APPROVED).active(true)
                .user(User.builder().id(2L).username("gym1").build())
                .build();
        branch = GymBranch.builder().id(22L).name("Chi nhánh 1").gymProfile(gym).build();

        when(sessionRepository.countByTicket_IdAndStatusNot(anyLong(), any())).thenReturn(0L);
        when(sessionRepository.save(any(TrainingSession.class))).thenAnswer(inv -> inv.getArgument(0));
        when(sessionRepository.findByTicket_IdOrderByDayIndexAsc(TICKET_ID)).thenReturn(List.of());
        when(ptProfileRepository.findById(PT_ID)).thenReturn(Optional.of(
                PtProfile.builder().id(PT_ID).displayName("PT A").build()));
        // Đặt lịch khoá hồ sơ PT để tuần tự hoá việc giữ chỗ — xem applyPt.
        when(ptProfileRepository.lockById(PT_ID)).thenReturn(Optional.of(
                PtProfile.builder().id(PT_ID).displayName("PT A").build()));
        // V85: validator trả khung giờ đã phân giải TỪ CA, không còn trả entity
        // pt_availabilities (bảng đã bị gỡ khỏi mô hình).
        // V93: tham số cuối là độ dài buổi vé yêu cầu (null = vé không ràng buộc).
        // Buổi nay là một CHUỖI slot, nên ResolvedSlot mang thêm danh sách slot.
        when(ptSlotValidator.resolveSlot(any(), any(), any(), any(), any(), any())).thenReturn(
                new PtSlotValidator.ResolvedSlot(null, SLOT, LocalTime.of(19, 0), List.of()));
    }

    private Ticket ticket(TicketKind kind, int dayCount, boolean withPt) {
        Ticket t = Ticket.builder()
                .id(TICKET_ID)
                .customer(User.builder().id(9L).username(USERNAME).fullName("Khách A").build())
                .ticketType(TicketType.builder().id(33L).name("Vé").build())
                .gymProfile(branch.getGymProfile())
                .gymBranch(branch)
                .kind(kind).dayCount(dayCount).withPt(withPt)
                .status(TicketStatus.ACTIVE)
                .payableAmount(BigDecimal.valueOf(1_000_000))
                .build();
        when(ticketRepository.findByIdAndCustomer_Username(TICKET_ID, USERNAME))
                .thenReturn(Optional.of(t));
        when(ticketRepository.lockOwned(TICKET_ID, USERNAME)).thenReturn(Optional.of(t));
        return t;
    }

    private TrainingSession session(Ticket t, LocalDate date, PtProfile pt) {
        TrainingSession s = TrainingSession.builder()
                .id(500L).ticket(t).gymBranch(branch)
                .dayIndex(1).sessionDate(date).status(SessionStatus.SCHEDULED)
                .ptProfile(pt).ptSlotStart(pt != null ? SLOT : null)
                .build();
        when(sessionRepository.findByIdAndTicket_Customer_Username(500L, USERNAME))
                .thenReturn(Optional.of(s));
        return s;
    }

    @Test
    void scheduleRejectsEarlierTimeOnSameDay() {
        ticket(TicketKind.DAY, 1, true);
        LocalDate date = LocalDate.now(com.fitmatch.service.support.SessionSchedulingValidator.SCHEDULING_ZONE);

        assertThatThrownBy(() -> service.schedule(USERNAME, TICKET_ID, ScheduleTicketRequest.builder()
                .date(date).ptId(PT_ID).slotStart(LocalTime.MIN).build()))
                .hasMessageContaining("khung giờ chưa bắt đầu");

        verify(sessionRepository, never()).save(any());
    }

    // ---------- đặt lịch ----------

    @Test
    void schedule_packageTicket_generatesConsecutiveDays() {
        Ticket t = ticket(TicketKind.PACKAGE, 5, false);
        LocalDate start = LocalDate.now().plusDays(3);

        service.schedule(USERNAME, TICKET_ID,
                ScheduleTicketRequest.builder().startDate(start).build());

        ArgumentCaptor<TrainingSession> captor = ArgumentCaptor.forClass(TrainingSession.class);
        verify(sessionRepository, org.mockito.Mockito.times(5)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(TrainingSession::getSessionDate)
                .containsExactly(start, start.plusDays(1), start.plusDays(2),
                        start.plusDays(3), start.plusDays(4));
        assertThat(captor.getAllValues()).extracting(TrainingSession::getDayIndex)
                .containsExactly(1, 2, 3, 4, 5);
    }

    /** startDate của vé là mốc tính hoàn tiền một phần — luôn là ngày sớm nhất. */
    @Test
    void schedule_setsTicketStartDateToEarliestDay() {
        Ticket t = ticket(TicketKind.PACKAGE, 3, false);
        LocalDate start = LocalDate.now().plusDays(2);

        service.schedule(USERNAME, TICKET_ID,
                ScheduleTicketRequest.builder().startDate(start).build());

        assertThat(t.getStartDate()).isEqualTo(start);
    }

    /** Câu 8: vé gói có PT được để trống PT ở vài ngày, bổ sung sau. */
    @Test
    void schedule_packageWithPt_allowsDaysWithoutPt() {
        ticket(TicketKind.PACKAGE, 3, true);
        LocalDate start = LocalDate.now().plusDays(1);

        service.schedule(USERNAME, TICKET_ID, ScheduleTicketRequest.builder()
                .startDate(start)
                .days(List.of(ScheduleTicketRequest.DayPt.builder()
                        .dayIndex(1).ptId(PT_ID).slotStart(SLOT).build()))
                .build());

        ArgumentCaptor<TrainingSession> captor = ArgumentCaptor.forClass(TrainingSession.class);
        verify(sessionRepository, org.mockito.Mockito.times(3)).save(captor.capture());
        assertThat(captor.getAllValues().get(0).getPtProfile()).isNotNull();
        assertThat(captor.getAllValues().get(1).getPtProfile()).isNull();
        assertThat(captor.getAllValues().get(2).getPtProfile()).isNull();
    }

    /** Vé không kèm PT thì không được gán PT — khách chưa trả phụ phí. */
    @Test
    void schedule_ptOnNonPtTicket_isRejected() {
        ticket(TicketKind.DAY, 1, false);

        assertThatThrownBy(() -> service.schedule(USERNAME, TICKET_ID,
                ScheduleTicketRequest.builder()
                        .date(LocalDate.now().plusDays(1)).ptId(PT_ID).slotStart(SLOT).build()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("không kèm PT");
    }

    @Test
    void schedule_dayTicketWithoutDate_isRejected() {
        ticket(TicketKind.DAY, 1, false);

        assertThatThrownBy(() -> service.schedule(USERNAME, TICKET_ID,
                ScheduleTicketRequest.builder().build()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("date is required");
    }

    /** Buổi không PT không được chạm PtSlotValidator. */
    @Test
    void schedule_withoutPt_neverCallsPtSlotValidator() {
        ticket(TicketKind.DAY, 1, false);

        service.schedule(USERNAME, TICKET_ID,
                ScheduleTicketRequest.builder().date(LocalDate.now().plusDays(1)).build());

        verify(ptSlotValidator, never()).resolveSlot(any(), any(), any(), any(), any(), any());
    }

    @Test
    void schedule_notifiesGymForEachDay() {
        ticket(TicketKind.PACKAGE, 4, false);

        service.schedule(USERNAME, TICKET_ID,
                ScheduleTicketRequest.builder().startDate(LocalDate.now().plusDays(1)).build());

        verify(notificationDispatcher, org.mockito.Mockito.times(4)).sessionBooked(any());
    }

    // ---------- dời ngày ----------

    @Test
    void schedule_retainsCancelledDayIndicesAndMapsPtToRequestedDay() {
        ticket(TicketKind.DAY, 1, true);
        when(sessionRepository.maxDayIndex(TICKET_ID)).thenReturn(1);

        service.schedule(USERNAME, TICKET_ID, ScheduleTicketRequest.builder()
                .date(LocalDate.now().plusDays(2)).ptId(PT_ID).slotStart(SLOT).build());

        ArgumentCaptor<TrainingSession> captor = ArgumentCaptor.forClass(TrainingSession.class);
        verify(sessionRepository).save(captor.capture());
        assertThat(captor.getValue().getDayIndex()).isEqualTo(2);
        assertThat(captor.getValue().getPtProfile().getId()).isEqualTo(PT_ID);
    }

    @Test
    void schedule_otherCustomersTicketIsRejectedBeforeCreatingSessions() {
        when(ticketRepository.lockOwned(TICKET_ID, USERNAME)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.schedule(USERNAME, TICKET_ID,
                ScheduleTicketRequest.builder().date(LocalDate.now().plusDays(2)).build()))
                .isInstanceOf(com.fitmatch.exception.ResourceNotFoundException.class);
        verify(sessionRepository, never()).save(any());
    }

    @Test
    void updateDate_movesSessionAndRecordsHistory() {
        Ticket t = ticket(TicketKind.DAY, 1, false);
        TrainingSession s = session(t, LocalDate.now().plusDays(3), null);
        LocalDate newDate = LocalDate.now().plusDays(6);

        service.updateDate(USERNAME, 500L, newDate);

        assertThat(s.getSessionDate()).isEqualTo(newDate);
        verify(sessionLifecycle).recordNote(any(), org.mockito.ArgumentMatchers.contains("Dời lịch"));
        verify(notificationDispatcher).sessionRescheduled(any(), any());
    }

    /** Dời sang ngày mới phải kiểm lại khung PT — PT có thể không rảnh ngày đó. */
    @Test
    void updateDate_withPt_revalidatesSlotOnNewDate() {
        Ticket t = ticket(TicketKind.DAY, 1, true);
        TrainingSession s = session(t, LocalDate.now().plusDays(3),
                PtProfile.builder().id(PT_ID).displayName("PT A").build());
        LocalDate newDate = LocalDate.now().plusDays(6);

        service.updateDate(USERNAME, 500L, newDate);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(ptProfileRepository, ptSlotValidator);
        order.verify(ptProfileRepository).lockById(PT_ID);
        order.verify(ptSlotValidator).resolveSlot(PT_ID, branch.getId(), newDate, SLOT, 500L,
                t.getMinutesPerDay());

        verify(ptSlotValidator).resolveSlot(PT_ID, branch.getId(), newDate, SLOT, 500L,
                t.getMinutesPerDay());
        assertThat(s.getPtSlotEnd()).isEqualTo(LocalTime.of(19, 0));
    }

    @Test
    void updateDate_canMoveTimeWithoutChangingTheTrainingDay() {
        Ticket ticket = ticket(TicketKind.DAY, 1, true);
        LocalDate day = LocalDate.now().plusDays(3);
        TrainingSession session = session(ticket, day, PtProfile.builder().id(PT_ID).build());
        LocalTime newStart = SLOT.plusHours(1);
        when(ptSlotValidator.resolveSlot(PT_ID, branch.getId(), day, newStart, 500L, ticket.getMinutesPerDay()))
                .thenReturn(new PtSlotValidator.ResolvedSlot(null, newStart, newStart.plusHours(1), List.of()));

        service.updateDate(USERNAME, 500L, day, newStart);

        assertThat(session.getSessionDate()).isEqualTo(day);
        assertThat(session.getPtSlotStart()).isEqualTo(newStart);
        assertThat(session.getPtSlotEnd()).isEqualTo(newStart.plusHours(1));
        verify(notificationDispatcher).sessionRescheduled(session, day);
    }

    @Test
    void updateDate_canSwitchTrainerAtTheSameTimeWithoutChangingTheTrainingDay() {
        Ticket ticket = ticket(TicketKind.DAY, 1, true);
        LocalDate day = LocalDate.now().plusDays(3);
        User formerTrainer = User.builder().username("previous-pt").build();
        TrainingSession session = session(ticket, day,
                PtProfile.builder().id(PT_ID).user(formerTrainer).build());
        PtProfile replacement = PtProfile.builder().id(29L).displayName("Available trainer").build();
        when(ptProfileRepository.lockById(29L)).thenReturn(Optional.of(replacement));
        when(ptProfileRepository.findById(29L)).thenReturn(Optional.of(replacement));

        var updated = service.updateDate(USERNAME, 500L, day, SLOT, 29L);

        assertThat(updated.getPtProfileId()).isEqualTo(29L);
        assertThat(session.getSessionDate()).isEqualTo(day);
        assertThat(session.getPtSlotStart()).isEqualTo(SLOT);
        verify(ptSlotValidator).resolveSlot(29L, branch.getId(), day, SLOT, 500L, ticket.getMinutesPerDay());
        verify(notificationDispatcher).sessionRescheduled(session, day);
        verify(notificationDispatcher).sessionPtReleased(500L, formerTrainer, day, SLOT);
    }

    @Test
    void updateDate_doesNotAddAnUnpaidTrainerToASelfTrainingSession() {
        Ticket ticket = ticket(TicketKind.DAY, 1, false);
        LocalDate day = LocalDate.now().plusDays(3);
        TrainingSession session = session(ticket, day, null);

        assertThatThrownBy(() -> service.updateDate(USERNAME, 500L, day.plusDays(1), SLOT, PT_ID))
                .isInstanceOf(BusinessException.class);

        assertThat(session.getPtProfile()).isNull();
        assertThat(session.getSessionDate()).isEqualTo(day);
        verify(sessionRepository, never()).save(any());
    }

    // ---------- PT ----------

    @Test
    void setPt_assignsSlotEndFromDeclaredAvailability() {
        Ticket t = ticket(TicketKind.PACKAGE, 5, true);
        TrainingSession s = session(t, LocalDate.now().plusDays(3), null);

        service.setPt(USERNAME, 500L,
                UpdateSessionPtRequest.builder().ptId(PT_ID).slotStart(SLOT).build());

        assertThat(s.getPtProfile()).isNotNull();
        assertThat(s.getPtSlotStart()).isEqualTo(SLOT);
        assertThat(s.getPtSlotEnd()).isEqualTo(LocalTime.of(19, 0));
        verify(notificationDispatcher).sessionPtAssigned(s);
    }

    @Test
    void setPt_onPastSession_isRejected() {
        Ticket t = ticket(TicketKind.PACKAGE, 5, true);
        session(t, LocalDate.now(), null);

        assertThatThrownBy(() -> service.setPt(USERNAME, 500L,
                UpdateSessionPtRequest.builder().ptId(PT_ID).slotStart(SLOT).build()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("quá hạn chỉnh sửa");
    }

    /** Bỏ PT không sinh hoàn tiền — phụ phí tính theo vé chứ không theo ngày. */
    @Test
    void removePt_clearsSlotWithoutRefund() {
        Ticket t = ticket(TicketKind.PACKAGE, 5, true);
        TrainingSession s = session(t, LocalDate.now().plusDays(3),
                PtProfile.builder().id(PT_ID).displayName("PT A").build());

        service.removePt(USERNAME, 500L);

        assertThat(s.getPtProfile()).isNull();
        assertThat(s.getPtSlotStart()).isNull();
        assertThat(s.getPtSlotEnd()).isNull();
        assertThat(t.getPayableAmount()).isEqualByComparingTo(BigDecimal.valueOf(1_000_000));
    }

    // ---------- check-in ----------

    @Test
    void checkIn_sessionWithoutPt_isRejected() {
        Ticket t = ticket(TicketKind.DAY, 1, false);
        session(t, LocalDate.now(), null);

        assertThatThrownBy(() -> service.checkIn(USERNAME, 500L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("có PT");
    }

    @Test
    void checkIn_onTrainingDay_setsTimestampWithoutChangingStatus() {
        Ticket t = ticket(TicketKind.DAY, 1, true);
        TrainingSession s = session(t, LocalDate.now(),
                PtProfile.builder().id(PT_ID).displayName("PT A").build());

        service.checkIn(USERNAME, 500L);

        assertThat(s.getCheckedInAt()).isNotNull();
        assertThat(s.getStatus()).isEqualTo(SessionStatus.SCHEDULED);
        verify(sessionLifecycle).recordNote(any(), org.mockito.ArgumentMatchers.contains("check-in"));
    }

    @Test
    void checkIn_outsideTrainingDay_isRejected() {
        Ticket t = ticket(TicketKind.DAY, 1, true);
        session(t, LocalDate.now().plusDays(2),
                PtProfile.builder().id(PT_ID).displayName("PT A").build());

        assertThatThrownBy(() -> service.checkIn(USERNAME, 500L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("trong ngày tập");
    }

    @Test
    void checkIn_twice_isRejected() {
        Ticket t = ticket(TicketKind.DAY, 1, true);
        TrainingSession s = session(t, LocalDate.now(),
                PtProfile.builder().id(PT_ID).displayName("PT A").build());
        s.setCheckedInAt(java.time.LocalDateTime.now().minusMinutes(5));

        assertThatThrownBy(() -> service.checkIn(USERNAME, 500L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("đã được check-in");
    }
}
