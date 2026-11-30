package com.fitmatch.service;

import com.fitmatch.common.enums.CatalogStatus;
import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.PaymentStatus;
import com.fitmatch.common.enums.PtStatus;
import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.common.enums.SettlementStatus;
import com.fitmatch.common.enums.TicketKind;
import com.fitmatch.common.enums.TicketStatus;
import com.fitmatch.common.enums.VerificationStatus;
import com.fitmatch.dto.payment.PaymentOrderResponse;
import com.fitmatch.dto.ticket.GroupClassRequest;
import com.fitmatch.dto.ticket.GroupClassResponse;
import com.fitmatch.dto.ticket.MarketplaceTicketTypeResponse;
import com.fitmatch.dto.ticket.TicketPurchaseResponse;
import com.fitmatch.dto.ticket.TrainingSessionResponse;
import com.fitmatch.entity.GroupClass;
import com.fitmatch.entity.GymBranch;
import com.fitmatch.entity.GymProfile;
import com.fitmatch.entity.PaymentOrder;
import com.fitmatch.entity.PtProfile;
import com.fitmatch.entity.Ticket;
import com.fitmatch.entity.TicketType;
import com.fitmatch.entity.TrainingSession;
import com.fitmatch.entity.User;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.repository.GroupClassRepository;
import com.fitmatch.repository.GymBranchRepository;
import com.fitmatch.repository.PaymentOrderRepository;
import com.fitmatch.repository.PtAssignmentRepository;
import com.fitmatch.repository.PtProfileRepository;
import com.fitmatch.repository.TicketRepository;
import com.fitmatch.repository.TicketTypeRepository;
import com.fitmatch.repository.TrainingSessionRepository;
import com.fitmatch.repository.UserRepository;
import com.fitmatch.service.support.BranchCapacityValidator;
import com.fitmatch.service.support.GymPricingPolicy;
import com.fitmatch.service.support.NotificationDispatcher;
import com.fitmatch.service.support.PtSlotValidator;
import com.fitmatch.service.support.SessionLifecycle;
import com.fitmatch.service.support.TicketLifecycle;
import com.fitmatch.service.support.TicketPromotionReleaser;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GroupClassServiceTest {

    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");

    @Mock private GroupClassRepository classes;
    @Mock private GymBranchRepository branches;
    @Mock private PtProfileRepository trainers;
    @Mock private PtAssignmentRepository assignments;
    @Mock private UserRepository users;
    @Mock private TicketTypeRepository ticketTypes;
    @Mock private TicketRepository tickets;
    @Mock private TrainingSessionRepository sessions;
    @Mock private PaymentService payments;
    @Mock private PtSlotValidator slots;
    @Mock private BranchCapacityValidator branchCapacity;
    @Mock private GymPricingPolicy pricingPolicy;
    @Mock private SessionLifecycle sessionLifecycle;
    @Mock private NotificationDispatcher notifications;
    @Mock private EntityManager database;
    @Mock private PaymentOrderRepository orders;
    @Mock private TicketRefundService refunds;
    @Mock private TicketLifecycle ticketLifecycle;
    @Mock private TicketPromotionReleaser promotions;
    @InjectMocks private GroupClassService service;

    private LocalDate futureDate() {
        return LocalDate.now(VIETNAM).plusDays(3);
    }

    private LocalDate pastDate() {
        return LocalDate.now(VIETNAM).minusDays(1);
    }

    private User user(Long id, String username, String fullName) {
        return User.builder().id(id).username(username).email(username + "@fitmatch.local")
                .passwordHash("hash").fullName(fullName).emailVerified(true).build();
    }

    private GymProfile approvedGym(Long id, String ownerUsername) {
        return GymProfile.builder()
                .id(id)
                .user(user(100L + id, ownerUsername, "Gym Owner"))
                .gymName("Fit Gym")
                .verificationStatus(VerificationStatus.APPROVED)
                .active(true)
                .build();
    }

    private GymBranch activeBranch(Long id, GymProfile gym, Integer capacity) {
        return GymBranch.builder()
                .id(id)
                .gymProfile(gym)
                .name("Branch " + id)
                .capacity(capacity)
                .active(true)
                .build();
    }

    private PtProfile activePt(Long id, GymProfile gym, String ptUsername) {
        return PtProfile.builder()
                .id(id)
                .user(user(200L + id, ptUsername, "Trainer " + id))
                .gymProfile(gym)
                .displayName("Trainer " + id)
                .status(PtStatus.ACTIVE)
                .active(true)
                .build();
    }

    private TicketType groupTicketType(Long id, GymProfile gym, BigDecimal price, BigDecimal ptPrice) {
        return TicketType.builder()
                .id(id)
                .gymProfile(gym)
                .kind(TicketKind.DAY)
                .dayCount(1)
                .name("Morning HIIT")
                .description("High intensity")
                .minutesPerDay(60)
                .price(price)
                .ptSurchargePerDay(ptPrice)
                .status(CatalogStatus.ARCHIVED)
                .active(false)
                .build();
    }

    private GroupClass groupClass(Long id, GymBranch branch, PtProfile pt, LocalDate date, GroupClass.State state) {
        TicketType type = groupTicketType(300L + id, branch.getGymProfile(),
                BigDecimal.valueOf(100_000), BigDecimal.valueOf(50_000));
        return GroupClass.builder()
                .id(id)
                .gymBranch(branch)
                .ptProfile(pt)
                .ticketType(type)
                .className("Morning HIIT")
                .classKey("morning hiit")
                .classDate(date)
                .startTime(LocalTime.of(10, 0))
                .endTime(LocalTime.of(11, 0))
                .durationMinutes(60)
                .seatPrice(BigDecimal.valueOf(150_000))
                .capacity(10)
                .minParticipants(2)
                .state(state)
                .build();
    }

    private GroupClassRequest validRequest(Long branchId, Long ptId, LocalDate date) {
        return new GroupClassRequest(
                "  Morning   HIIT ",
                branchId,
                ptId,
                date,
                LocalTime.of(10, 0),
                60,
                BigDecimal.valueOf(100_000),
                10,
                "Desc",
                BigDecimal.valueOf(50_000),
                2
        );
    }

    // --- create / update ---

    @Test
    void create_validRequest_persistsArchivedTicketTypeAndOpenClass() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        LocalDate date = futureDate();
        GroupClassRequest req = validRequest(10L, 20L, date);

        when(branches.findByIdAndGymProfile_User_Username(10L, "gym1")).thenReturn(Optional.of(branch));
        when(ticketTypes.save(any(TicketType.class))).thenAnswer(inv -> {
            TicketType t = inv.getArgument(0);
            t.setId(99L);
            return t;
        });
        when(trainers.lockById(20L)).thenReturn(Optional.of(pt));
        when(slots.resolveGroupSlot(20L, 10L, date, LocalTime.of(10, 0), 60, null))
                .thenReturn(new PtSlotValidator.ResolvedSlot(null, LocalTime.of(10, 0), LocalTime.of(11, 0), List.of()));
        when(classes.save(any(GroupClass.class))).thenAnswer(inv -> {
            GroupClass g = inv.getArgument(0);
            g.setId(55L);
            return g;
        });

        GroupClassResponse res = service.create("gym1", req);

        assertThat(res.id()).isEqualTo(55L);
        assertThat(res.name()).isEqualTo("Morning   HIIT");
        assertThat(res.price()).isEqualByComparingTo("150000");
        assertThat(res.state()).isEqualTo(GroupClass.State.OPEN);
        assertThat(res.editable()).isTrue();
        verify(pricingPolicy).validate(BigDecimal.valueOf(100_000), BigDecimal.valueOf(50_000));
    }

    @Test
    void create_rejectsWhenSeatPriceExceedsMaxPrice() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        when(branches.findByIdAndGymProfile_User_Username(10L, "gym1")).thenReturn(Optional.of(branch));

        GroupClassRequest req = new GroupClassRequest(
                "Expensive", 10L, 20L, futureDate(), LocalTime.of(10, 0), 60,
                BigDecimal.valueOf(GymPricingPolicy.MAX_PRICE), 10, null, BigDecimal.ONE, 2);

        assertThatThrownBy(() -> service.create("gym1", req))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
        verify(classes, never()).save(any());
    }

    @Test
    void create_rejectsWhenMinParticipantsExceedsCapacity() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        when(branches.findByIdAndGymProfile_User_Username(10L, "gym1")).thenReturn(Optional.of(branch));

        GroupClassRequest req = new GroupClassRequest(
                "Invalid Min", 10L, 20L, futureDate(), LocalTime.of(10, 0), 60,
                BigDecimal.valueOf(100_000), 5, null, BigDecimal.ZERO, 6);

        assertThatThrownBy(() -> service.create("gym1", req))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
    }

    @Test
    void create_rejectsWhenCapacityExceedsBranchCapacity() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 8);
        when(branches.findByIdAndGymProfile_User_Username(10L, "gym1")).thenReturn(Optional.of(branch));

        GroupClassRequest req = new GroupClassRequest(
                "OverCap", 10L, 20L, futureDate(), LocalTime.of(10, 0), 60,
                BigDecimal.valueOf(100_000), 10, null, BigDecimal.ZERO, 2);

        assertThatThrownBy(() -> service.create("gym1", req))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    @Test
    void create_rejectsPastStartTime() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        when(branches.findByIdAndGymProfile_User_Username(10L, "gym1")).thenReturn(Optional.of(branch));

        GroupClassRequest req = validRequest(10L, 20L, pastDate());

        assertThatThrownBy(() -> service.create("gym1", req))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    @Test
    void create_rejectsForeignPtFromDifferentGym() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymProfile otherGym = approvedGym(2L, "gym2");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile foreignPt = activePt(20L, otherGym, "ptOther");

        when(branches.findByIdAndGymProfile_User_Username(10L, "gym1")).thenReturn(Optional.of(branch));
        when(trainers.lockById(20L)).thenReturn(Optional.of(foreignPt));

        GroupClassRequest req = validRequest(10L, 20L, futureDate());

        assertThatThrownBy(() -> service.create("gym1", req))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    @Test
    void update_rejectsWhenClassHasCommitments() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        GroupClass existing = groupClass(50L, branch, pt, futureDate(), GroupClass.State.OPEN);

        when(classes.lockById(50L)).thenReturn(Optional.of(existing));
        when(tickets.countPendingGroupSeats(eq(50L), any(LocalDateTime.class))).thenReturn(1L);

        assertThatThrownBy(() -> service.update("gym1", 50L, validRequest(10L, 20L, futureDate())))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    @Test
    void update_noCommitments_updatesGroupAndTicketType() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        LocalDate newDate = futureDate().plusDays(1);
        GroupClass existing = groupClass(50L, branch, pt, futureDate(), GroupClass.State.OPEN);

        when(classes.lockById(50L)).thenReturn(Optional.of(existing));
        when(tickets.countPendingGroupSeats(eq(50L), any(LocalDateTime.class))).thenReturn(0L);
        when(sessions.existsByGroupClass_Id(50L)).thenReturn(false);
        when(branches.findByIdAndGymProfile_User_Username(10L, "gym1")).thenReturn(Optional.of(branch));
        when(trainers.lockById(20L)).thenReturn(Optional.of(pt));
        when(slots.resolveGroupSlot(20L, 10L, newDate, LocalTime.of(10, 0), 60, 50L))
                .thenReturn(new PtSlotValidator.ResolvedSlot(null, LocalTime.of(10, 0), LocalTime.of(11, 0), List.of()));

        GroupClassRequest req = new GroupClassRequest(
                "Updated Yoga", 10L, 20L, newDate, LocalTime.of(10, 0), 60,
                BigDecimal.valueOf(120_000), 12, "New desc", BigDecimal.valueOf(30_000), 3);

        GroupClassResponse res = service.update("gym1", 50L, req);

        assertThat(res.name()).isEqualTo("Updated Yoga");
        assertThat(res.capacity()).isEqualTo(12);
        assertThat(existing.getTicketType().getPrice()).isEqualByComparingTo("120000");
        assertThat(existing.getTicketType().getPtSurchargePerDay()).isEqualByComparingTo("30000");
    }

    // --- close ---

    @Test
    void close_zeroCommitments_setsStateCancelled() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        GroupClass group = groupClass(50L, branch, pt, futureDate(), GroupClass.State.OPEN);

        when(classes.lockById(50L)).thenReturn(Optional.of(group));
        when(tickets.countPendingGroupSeats(eq(50L), any(LocalDateTime.class))).thenReturn(0L);
        when(sessions.existsByGroupClass_Id(50L)).thenReturn(false);

        GroupClassResponse res = service.close("gym1", 50L);

        assertThat(res.state()).isEqualTo(GroupClass.State.CANCELLED);
        assertThat(group.getState()).isEqualTo(GroupClass.State.CANCELLED);
    }

    @Test
    void close_withCommitments_setsStateClosed() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        GroupClass group = groupClass(50L, branch, pt, futureDate(), GroupClass.State.OPEN);

        when(classes.lockById(50L)).thenReturn(Optional.of(group));
        when(tickets.countPendingGroupSeats(eq(50L), any(LocalDateTime.class))).thenReturn(1L);

        GroupClassResponse res = service.close("gym1", 50L);

        assertThat(res.state()).isEqualTo(GroupClass.State.CLOSED);
        assertThat(group.getState()).isEqualTo(GroupClass.State.CLOSED);
    }

    // --- cancel ---

    @Test
    void cancel_afterStart_throwsConflict() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        GroupClass started = groupClass(50L, branch, pt, pastDate(), GroupClass.State.OPEN);

        when(classes.lockById(50L)).thenReturn(Optional.of(started));

        assertThatThrownBy(() -> service.cancel("gym1", 50L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    @Test
    void cancel_preStart_cancelsPendingOrdersAndRefundsScheduledSessions() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        GroupClass group = groupClass(50L, branch, pt, futureDate(), GroupClass.State.OPEN);

        Ticket pendingTicket = Ticket.builder().id(101L).customer(user(1L, "c1", "C1"))
                .ticketType(group.getTicketType()).gymProfile(gym).gymBranch(branch).groupClass(group)
                .kind(TicketKind.DAY).dayCount(1).unitPrice(BigDecimal.TEN).totalAmount(BigDecimal.TEN)
                .payableAmount(BigDecimal.TEN).status(TicketStatus.PENDING_PAYMENT).build();
        PaymentOrder pendingOrder = PaymentOrder.builder().id(201L).ticket(pendingTicket)
                .refCode("FM201").amount(BigDecimal.TEN).status(PaymentStatus.PENDING).build();

        Ticket activeTicket = Ticket.builder().id(102L).customer(user(2L, "c2", "C2"))
                .ticketType(group.getTicketType()).gymProfile(gym).gymBranch(branch).groupClass(group)
                .kind(TicketKind.DAY).dayCount(1).unitPrice(BigDecimal.TEN).totalAmount(BigDecimal.TEN)
                .payableAmount(BigDecimal.TEN).status(TicketStatus.ACTIVE).build();
        TrainingSession scheduledSession = TrainingSession.builder().id(301L).ticket(activeTicket)
                .gymBranch(branch).groupClass(group).ptProfile(pt).dayIndex(1)
                .sessionDate(futureDate()).status(SessionStatus.SCHEDULED).build();

        when(classes.lockById(50L)).thenReturn(Optional.of(group));
        when(tickets.findByGroupClass_IdAndStatusOrderById(50L, TicketStatus.PENDING_PAYMENT))
                .thenReturn(List.of(pendingTicket));
        when(orders.findByTicket_Id(101L)).thenReturn(Optional.of(pendingOrder));
        when(sessions.findByGroupClass_IdAndStatusInOrderById(50L, List.of(SessionStatus.SCHEDULED)))
                .thenReturn(List.of(scheduledSession));

        GroupClassResponse res = service.cancel("gym1", 50L);

        assertThat(res.state()).isEqualTo(GroupClass.State.CANCELLED);
        assertThat(group.getStartCheckedAt()).isNotNull();
        assertThat(pendingOrder.getStatus()).isEqualTo(PaymentStatus.CANCELLED);
        verify(database).refresh(pendingOrder, LockModeType.PESSIMISTIC_WRITE);
        verify(database).refresh(pendingTicket, LockModeType.PESSIMISTIC_WRITE);
        verify(ticketLifecycle).transition(pendingTicket, TicketStatus.CANCELLED, "Phòng gym hủy lớp trước giờ bắt đầu");
        verify(promotions).release(pendingTicket);
        verify(notifications).ticketPaymentFailed(pendingTicket, "Phòng gym hủy lớp trước giờ bắt đầu");

        verify(database).refresh(activeTicket, LockModeType.PESSIMISTIC_WRITE);
        verify(database).refresh(scheduledSession, LockModeType.PESSIMISTIC_WRITE);
        verify(sessionLifecycle).transition(scheduledSession, SessionStatus.CANCELLED, "Phòng gym hủy lớp trước giờ bắt đầu");
        verify(refunds).refundCancelledGroupSeat(activeTicket, "Phòng gym hủy lớp trước giờ bắt đầu");
        verify(notifications).groupClassCancelled(scheduledSession, "Phòng gym hủy lớp trước giờ bắt đầu");
    }

    // --- evaluateStart ---

    @Test
    void evaluateStart_alreadyChecked_isIdempotent() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        GroupClass group = groupClass(50L, branch, pt, pastDate(), GroupClass.State.CLOSED);
        group.setStartCheckedAt(LocalDateTime.now(VIETNAM).minusMinutes(5));

        when(classes.lockById(50L)).thenReturn(Optional.of(group));

        service.evaluateStart(50L);

        verifyNoInteractions(sessions, refunds, ticketLifecycle, sessionLifecycle);
    }

    @Test
    void evaluateStart_belowMinParticipantsWithinThreeHours_cancelsAndRefunds() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        LocalDateTime start = LocalDateTime.now(VIETNAM).plusHours(3).minusMinutes(1);
        GroupClass group = groupClass(50L, branch, pt, start.toLocalDate(), GroupClass.State.OPEN);
        group.setStartTime(start.toLocalTime());
        group.setMinParticipants(3);

        Ticket activeTicket = Ticket.builder().id(102L).customer(user(2L, "c2", "C2"))
                .ticketType(group.getTicketType()).gymProfile(gym).gymBranch(branch).groupClass(group)
                .kind(TicketKind.DAY).dayCount(1).unitPrice(BigDecimal.TEN).totalAmount(BigDecimal.TEN)
                .payableAmount(BigDecimal.TEN).status(TicketStatus.ACTIVE).build();
        TrainingSession scheduledSession = TrainingSession.builder().id(301L).ticket(activeTicket)
                .gymBranch(branch).groupClass(group).ptProfile(pt).dayIndex(1)
                .sessionDate(group.getClassDate()).status(SessionStatus.SCHEDULED).build();

        when(classes.lockById(50L)).thenReturn(Optional.of(group));
        when(sessions.countByGroupClass_IdAndStatusIn(eq(50L), any())).thenReturn(1L);
        when(tickets.findByGroupClass_IdAndStatusOrderById(50L, TicketStatus.PENDING_PAYMENT)).thenReturn(List.of());
        when(sessions.findByGroupClass_IdAndStatusInOrderById(50L, List.of(SessionStatus.SCHEDULED)))
                .thenReturn(List.of(scheduledSession));

        service.evaluateStart(50L);

        assertThat(group.getState()).isEqualTo(GroupClass.State.CANCELLED);
        assertThat(group.getStartCheckedAt()).isNotNull();
        service.evaluateStart(50L);
        InOrder refundAndNotification = inOrder(refunds, notifications);
        refundAndNotification.verify(refunds).refundCancelledGroupSeat(activeTicket, "Lớp không đủ số học viên tối thiểu");
        refundAndNotification.verify(notifications).groupClassCancelled(scheduledSession, "Lớp không đủ số học viên tối thiểu");
        refundAndNotification.verifyNoMoreInteractions();
    }

    @Test
    void evaluateStart_beforeCutoff_doesNotAssessOrRefund() {
        GymProfile gym = approvedGym(1L, "gym1");
        LocalDateTime start = LocalDateTime.now(VIETNAM).plusHours(3).plusMinutes(1);
        GroupClass group = groupClass(50L, activeBranch(10L, gym, 20), activePt(20L, gym, "pt1"),
                start.toLocalDate(), GroupClass.State.OPEN);
        group.setStartTime(start.toLocalTime());
        when(classes.lockById(50L)).thenReturn(Optional.of(group));

        service.evaluateStart(50L);

        assertThat(group.getState()).isEqualTo(GroupClass.State.OPEN);
        verifyNoInteractions(sessions, refunds, notifications);
    }

    @Test
    void evaluateStart_afterCutoffWithEnoughParticipants_leavesEnrollmentOpenUntilStart() {
        GymProfile gym = approvedGym(1L, "gym1");
        LocalDateTime start = LocalDateTime.now(VIETNAM).plusHours(1);
        GroupClass group = groupClass(50L, activeBranch(10L, gym, 20), activePt(20L, gym, "pt1"),
                start.toLocalDate(), GroupClass.State.OPEN);
        group.setStartTime(start.toLocalTime());
        group.setMinParticipants(2);
        when(classes.lockById(50L)).thenReturn(Optional.of(group));
        when(sessions.countByGroupClass_IdAndStatusIn(eq(50L), any())).thenReturn(2L);

        service.evaluateStart(50L);

        assertThat(group.getState()).isEqualTo(GroupClass.State.OPEN);
        assertThat(group.getStartCheckedAt()).isNull();
        verifyNoInteractions(refunds, notifications);
    }

    @Test
    void evaluateStart_ptUnavailable_cancelsAndRefunds() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        pt.setStatus(PtStatus.SUSPENDED);
        GroupClass group = groupClass(50L, branch, pt, pastDate(), GroupClass.State.OPEN);
        group.setMinParticipants(1);

        when(classes.lockById(50L)).thenReturn(Optional.of(group));
        when(sessions.countByGroupClass_IdAndStatusIn(eq(50L), any())).thenReturn(2L);
        when(tickets.findByGroupClass_IdAndStatusOrderById(50L, TicketStatus.PENDING_PAYMENT)).thenReturn(List.of());
        when(sessions.findByGroupClass_IdAndStatusInOrderById(50L, List.of(SessionStatus.SCHEDULED))).thenReturn(List.of());

        service.evaluateStart(50L);

        assertThat(group.getState()).isEqualTo(GroupClass.State.CANCELLED);
        assertThat(group.getStartCheckedAt()).isNotNull();
    }

    @Test
    void evaluateStart_viableClass_closesAndSetsStartCheckedAtAndCancelsPending() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        GroupClass group = groupClass(50L, branch, pt, pastDate(), GroupClass.State.OPEN);
        group.setMinParticipants(2);

        Ticket pendingTicket = Ticket.builder().id(101L).customer(user(1L, "c1", "C1"))
                .ticketType(group.getTicketType()).gymProfile(gym).gymBranch(branch).groupClass(group)
                .kind(TicketKind.DAY).dayCount(1).unitPrice(BigDecimal.TEN).totalAmount(BigDecimal.TEN)
                .payableAmount(BigDecimal.TEN).status(TicketStatus.PENDING_PAYMENT).build();

        when(classes.lockById(50L)).thenReturn(Optional.of(group));
        when(sessions.countByGroupClass_IdAndStatusIn(eq(50L), any())).thenReturn(2L);
        when(assignments.existsByPtProfile_IdAndGymBranch_Id(20L, 10L)).thenReturn(true);
        when(tickets.findByGroupClass_IdAndStatusOrderById(50L, TicketStatus.PENDING_PAYMENT))
                .thenReturn(List.of(pendingTicket));
        when(orders.findByTicket_Id(101L)).thenReturn(Optional.empty());

        service.evaluateStart(50L);

        assertThat(group.getState()).isEqualTo(GroupClass.State.CLOSED);
        assertThat(group.getStartCheckedAt()).isNotNull();
        verify(ticketLifecycle).transition(pendingTicket, TicketStatus.CANCELLED, "Lớp đã bắt đầu");
        verify(refunds, never()).refundCancelledGroupSeat(any(), anyString());
    }

    // --- checkout ---

    @Test
    void checkout_pendingSeatExists_reusesExistingTicketAndOrderIdempotently() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        GroupClass group = groupClass(50L, branch, pt, futureDate(), GroupClass.State.OPEN);
        User customer = user(1L, "cust1", "Customer One");
        Ticket pending = Ticket.builder().id(77L).customer(customer).ticketType(group.getTicketType())
                .gymProfile(gym).gymBranch(branch).groupClass(group).kind(TicketKind.DAY).dayCount(1)
                .unitPrice(BigDecimal.valueOf(100_000)).totalAmount(BigDecimal.valueOf(150_000))
                .payableAmount(BigDecimal.valueOf(150_000)).status(TicketStatus.PENDING_PAYMENT).build();
        PaymentOrderResponse existingOrder = PaymentOrderResponse.builder().id(88L).ticketId(77L)
                .refCode("FM77").amount(BigDecimal.valueOf(150_000)).status(PaymentStatus.PENDING).build();

        when(classes.lockById(50L)).thenReturn(Optional.of(group));
        when(assignments.existsByPtProfile_IdAndGymBranch_Id(20L, 10L)).thenReturn(true);
        when(users.findByUsername("cust1")).thenReturn(Optional.of(customer));
        when(tickets.findPendingGroupSeat(eq(50L), eq(1L), any(LocalDateTime.class))).thenReturn(Optional.of(pending));
        when(payments.getForTicketCustomer(77L, "cust1")).thenReturn(existingOrder);

        TicketPurchaseResponse res = service.checkout("cust1", 50L);

        assertThat(res.getTicket().getId()).isEqualTo(77L);
        assertThat(res.getPaymentOrder().getRefCode()).isEqualTo("FM77");
        verify(tickets, never()).save(any());
        verify(payments, never()).createOrderForTicket(any());
    }

    @Test
    void checkout_duplicateCustomerWithActiveSession_rejected() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        GroupClass group = groupClass(50L, branch, pt, futureDate(), GroupClass.State.OPEN);
        User customer = user(1L, "cust1", "Customer One");

        when(classes.lockById(50L)).thenReturn(Optional.of(group));
        when(assignments.existsByPtProfile_IdAndGymBranch_Id(20L, 10L)).thenReturn(true);
        when(users.findByUsername("cust1")).thenReturn(Optional.of(customer));
        when(tickets.findPendingGroupSeat(eq(50L), eq(1L), any(LocalDateTime.class))).thenReturn(Optional.empty());
        when(sessions.existsByGroupClass_IdAndTicket_Customer_IdAndStatusIn(eq(50L), eq(1L), any())).thenReturn(true);

        assertThatThrownBy(() -> service.checkout("cust1", 50L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    @Test
    void checkout_fullCapacity_rejected() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        GroupClass group = groupClass(50L, branch, pt, futureDate(), GroupClass.State.OPEN);
        group.setCapacity(4);
        User customer = user(1L, "cust1", "Customer One");

        when(classes.lockById(50L)).thenReturn(Optional.of(group));
        when(assignments.existsByPtProfile_IdAndGymBranch_Id(20L, 10L)).thenReturn(true);
        when(users.findByUsername("cust1")).thenReturn(Optional.of(customer));
        when(tickets.findPendingGroupSeat(eq(50L), eq(1L), any(LocalDateTime.class))).thenReturn(Optional.empty());
        when(sessions.existsByGroupClass_IdAndTicket_Customer_IdAndStatusIn(eq(50L), eq(1L), any())).thenReturn(false);
        when(tickets.countPendingGroupSeats(eq(50L), any(LocalDateTime.class))).thenReturn(2L);
        when(sessions.countByGroupClass_IdAndStatusIn(eq(50L), any())).thenReturn(2L);

        assertThatThrownBy(() -> service.checkout("cust1", 50L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
        verify(tickets, never()).save(any());
    }

    // --- hasValidPaymentHold & confirmSeat ---

    @Test
    void hasValidPaymentHold_validHold_returnsTrue() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        GroupClass group = groupClass(50L, branch, pt, futureDate(), GroupClass.State.OPEN);
        Ticket ticket = Ticket.builder().id(77L).groupClass(group).status(TicketStatus.PENDING_PAYMENT).build();
        PaymentOrder order = PaymentOrder.builder().id(88L).ticket(ticket).status(PaymentStatus.PENDING)
                .expiresAt(LocalDateTime.now(VIETNAM).plusMinutes(10)).build();

        when(classes.lockById(50L)).thenReturn(Optional.of(group));
        when(assignments.existsByPtProfile_IdAndGymBranch_Id(20L, 10L)).thenReturn(true);

        assertThat(service.hasValidPaymentHold(order)).isTrue();
        verify(database).refresh(order, LockModeType.PESSIMISTIC_WRITE);
        verify(database).refresh(ticket);
    }

    @Test
    void hasValidPaymentHold_afterCutoffWithTooFewParticipants_rejectsLateConfirmation() {
        GymProfile gym = approvedGym(1L, "gym1");
        LocalDateTime start = LocalDateTime.now(VIETNAM).plusHours(2);
        GroupClass group = groupClass(50L, activeBranch(10L, gym, 20), activePt(20L, gym, "pt1"),
                start.toLocalDate(), GroupClass.State.OPEN);
        group.setStartTime(start.toLocalTime());
        Ticket ticket = Ticket.builder().id(77L).groupClass(group).status(TicketStatus.PENDING_PAYMENT).build();
        PaymentOrder order = PaymentOrder.builder().id(88L).ticket(ticket).status(PaymentStatus.PENDING)
                .expiresAt(LocalDateTime.now(VIETNAM).plusMinutes(10)).build();
        when(classes.lockById(50L)).thenReturn(Optional.of(group));
        when(assignments.existsByPtProfile_IdAndGymBranch_Id(20L, 10L)).thenReturn(true);

        assertThat(service.hasValidPaymentHold(order)).isFalse();
    }

    @Test
    void hasValidPaymentHold_cancelledGroupOrExpiredOrder_returnsFalse() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        GroupClass cancelledGroup = groupClass(50L, branch, pt, futureDate(), GroupClass.State.CANCELLED);
        Ticket ticket = Ticket.builder().id(77L).groupClass(cancelledGroup).status(TicketStatus.PENDING_PAYMENT).build();
        PaymentOrder order = PaymentOrder.builder().id(88L).ticket(ticket).status(PaymentStatus.PENDING)
                .expiresAt(LocalDateTime.now(VIETNAM).plusMinutes(10)).build();

        when(classes.lockById(50L)).thenReturn(Optional.of(cancelledGroup));

        assertThat(service.hasValidPaymentHold(order)).isFalse();
    }

    @Test
    void confirmSeat_groupTicket_savesSessionSetsStartDateAndNotifies() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        LocalDate date = futureDate();
        GroupClass group = groupClass(50L, branch, pt, date, GroupClass.State.OPEN);
        Ticket ticket = Ticket.builder().id(77L).customer(user(1L, "c1", "C1"))
                .gymProfile(gym).gymBranch(branch).groupClass(group).build();

        when(sessions.save(any(TrainingSession.class))).thenAnswer(inv -> inv.getArgument(0));

        service.confirmSeat(ticket);

        ArgumentCaptor<TrainingSession> captor = ArgumentCaptor.forClass(TrainingSession.class);
        verify(sessions).save(captor.capture());
        TrainingSession saved = captor.getValue();
        assertThat(saved.getStatus()).isEqualTo(SessionStatus.SCHEDULED);
        assertThat(saved.getGroupClass()).isSameAs(group);
        assertThat(saved.getSessionDate()).isEqualTo(date);
        assertThat(ticket.getStartDate()).isEqualTo(date);
        verify(notifications).sessionBooked(saved);
    }

    // --- alternatives & transfer ---

    @Test
    void alternatives_filtersMatchingOpenClassesWithSeatsLeft() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        GroupClass source = groupClass(10L, branch, pt, futureDate(), GroupClass.State.OPEN);
        GroupClass matchWithSeat = groupClass(11L, branch, pt, futureDate().plusDays(1), GroupClass.State.OPEN);
        GroupClass fullMatch = groupClass(12L, branch, pt, futureDate().plusDays(2), GroupClass.State.OPEN);
        fullMatch.setCapacity(2);
        GroupClass differentKey = groupClass(13L, branch, pt, futureDate().plusDays(3), GroupClass.State.OPEN);
        differentKey.setClassKey("evening pilates");

        Ticket ticket = Ticket.builder().id(77L).customer(user(1L, "cust1", "C1"))
                .gymProfile(gym).gymBranch(branch).groupClass(source).ticketType(source.getTicketType())
                .status(TicketStatus.ACTIVE).settlementStatus(SettlementStatus.HELD).build();
        TrainingSession session = TrainingSession.builder().id(500L).ticket(ticket).gymBranch(branch)
                .groupClass(source).ptProfile(pt).sessionDate(futureDate()).ptSlotStart(LocalTime.of(10, 0))
                .status(SessionStatus.SCHEDULED).build();

        when(sessions.findById(500L)).thenReturn(Optional.of(session));
        when(classes.findByGymBranch_GymProfile_IdAndClassDateGreaterThanEqualOrderByClassDateAscStartTimeAsc(
                eq(1L), any(LocalDate.class)))
                .thenReturn(List.of(source, matchWithSeat, fullMatch, differentKey));
        when(assignments.existsByPtProfile_IdAndGymBranch_Id(20L, 10L)).thenReturn(true);
        when(tickets.countPendingGroupSeats(eq(11L), any())).thenReturn(0L);
        when(sessions.countByGroupClass_IdAndStatusIn(eq(11L), any())).thenReturn(1L);
        when(tickets.countPendingGroupSeats(eq(12L), any())).thenReturn(1L);
        when(sessions.countByGroupClass_IdAndStatusIn(eq(12L), any())).thenReturn(1L);

        List<GroupClassResponse> res = service.alternatives("cust1", 500L);

        assertThat(res).extracting(GroupClassResponse::id).containsExactly(11L);
    }

    @Test
    void transfer_differentPt_locksAscendingUpdatesSessionAndNotifiesFormerPt() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch1 = activeBranch(10L, gym, 20);
        GymBranch branch2 = activeBranch(11L, gym, 20);
        PtProfile pt1 = activePt(20L, gym, "pt1");
        PtProfile pt2 = activePt(21L, gym, "pt2");

        // sourceId (200) > destinationId (100) to verify ascending lock order
        GroupClass source = groupClass(200L, branch1, pt1, futureDate(), GroupClass.State.OPEN);
        GroupClass destination = groupClass(100L, branch2, pt2, futureDate().plusDays(1), GroupClass.State.OPEN);

        Ticket ticket = Ticket.builder().id(77L).customer(user(1L, "cust1", "C1"))
                .gymProfile(gym).gymBranch(branch1).groupClass(source).ticketType(source.getTicketType())
                .status(TicketStatus.ACTIVE).settlementStatus(SettlementStatus.HELD).build();
        TrainingSession session = TrainingSession.builder().id(500L).ticket(ticket).gymBranch(branch1)
                .groupClass(source).ptProfile(pt1).sessionDate(futureDate()).ptSlotStart(LocalTime.of(10, 0))
                .ptSlotEnd(LocalTime.of(11, 0)).status(SessionStatus.SCHEDULED)
                .gymAcknowledgedAt(LocalDateTime.now(VIETNAM)).ptAcknowledgedAt(LocalDateTime.now(VIETNAM))
                .build();

        when(sessions.findById(500L)).thenReturn(Optional.of(session));
        when(classes.lockById(100L)).thenReturn(Optional.of(destination));
        when(classes.lockById(200L)).thenReturn(Optional.of(source));
        when(assignments.existsByPtProfile_IdAndGymBranch_Id(21L, 11L)).thenReturn(true);
        when(sessions.existsByGroupClass_IdAndTicket_Customer_IdAndStatusIn(eq(100L), eq(1L), any())).thenReturn(false);
        when(tickets.findPendingGroupSeat(eq(100L), eq(1L), any())).thenReturn(Optional.empty());
        when(tickets.countPendingGroupSeats(eq(100L), any())).thenReturn(0L);
        when(sessions.countByGroupClass_IdAndStatusIn(eq(100L), any())).thenReturn(0L);

        TrainingSessionResponse res = service.transfer("cust1", 500L, 100L);

        InOrder order = inOrder(classes);
        order.verify(classes).lockById(100L);
        order.verify(classes).lockById(200L);

        assertThat(res.getGroupClassId()).isEqualTo(100L);
        assertThat(session.getGymBranch()).isSameAs(branch2);
        assertThat(session.getPtProfile()).isSameAs(pt2);
        assertThat(session.getGymAcknowledgedAt()).isNull();
        assertThat(session.getPtAcknowledgedAt()).isNull();
        assertThat(ticket.getGroupClass()).isSameAs(destination);
        verify(branchCapacity).assertAvailable(session);
        verify(sessionLifecycle).recordNote(session, "Chuyển lớp 200 → 100");
        verify(notifications).sessionRescheduled(session, source.getClassDate());
        verify(notifications).sessionPtReleased(500L, pt1.getUser(), source.getClassDate(), source.getStartTime());
    }

    @Test
    void transfer_within12Hours_rejected() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        LocalDateTime within12h = LocalDateTime.now(VIETNAM).plusHours(6);
        GroupClass source = groupClass(100L, branch, pt, within12h.toLocalDate(), GroupClass.State.OPEN);
        source.setStartTime(within12h.toLocalTime());
        GroupClass destination = groupClass(101L, branch, pt, futureDate(), GroupClass.State.OPEN);

        Ticket ticket = Ticket.builder().id(77L).customer(user(1L, "cust1", "C1"))
                .gymProfile(gym).gymBranch(branch).groupClass(source).ticketType(source.getTicketType())
                .status(TicketStatus.ACTIVE).settlementStatus(SettlementStatus.HELD).build();
        TrainingSession session = TrainingSession.builder().id(500L).ticket(ticket).gymBranch(branch)
                .groupClass(source).ptProfile(pt).sessionDate(within12h.toLocalDate())
                .ptSlotStart(within12h.toLocalTime()).status(SessionStatus.SCHEDULED).build();

        when(sessions.findById(500L)).thenReturn(Optional.of(session));
        when(classes.lockById(100L)).thenReturn(Optional.of(source));
        when(classes.lockById(101L)).thenReturn(Optional.of(destination));

        assertThatThrownBy(() -> service.transfer("cust1", 500L, 101L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("12 giờ")
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    @Test
    void transfer_invalidSettlementStatusOrMismatch_rejected() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        GroupClass source = groupClass(100L, branch, pt, futureDate(), GroupClass.State.OPEN);
        GroupClass mismatch = groupClass(101L, branch, pt, futureDate().plusDays(1), GroupClass.State.OPEN);
        mismatch.setDurationMinutes(90);

        Ticket settledTicket = Ticket.builder().id(77L).customer(user(1L, "cust1", "C1"))
                .gymProfile(gym).gymBranch(branch).groupClass(source).ticketType(source.getTicketType())
                .status(TicketStatus.ACTIVE).settlementStatus(SettlementStatus.RELEASED).build();
        TrainingSession session = TrainingSession.builder().id(500L).ticket(settledTicket).gymBranch(branch)
                .groupClass(source).ptProfile(pt).sessionDate(futureDate()).ptSlotStart(LocalTime.of(10, 0))
                .status(SessionStatus.SCHEDULED).build();

        when(sessions.findById(500L)).thenReturn(Optional.of(session));
        when(classes.lockById(100L)).thenReturn(Optional.of(source));
        when(classes.lockById(101L)).thenReturn(Optional.of(mismatch));

        assertThatThrownBy(() -> service.transfer("cust1", 500L, 101L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        settledTicket.setSettlementStatus(SettlementStatus.HELD);
        assertThatThrownBy(() -> service.transfer("cust1", 500L, 101L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    // --- requireCanAttend ---

    @Test
    void requireCanAttend_preStartOrBelowMinParticipants_throwsConflict() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        LocalDate classDate = LocalDate.of(2026, 12, 1);
        GroupClass group = groupClass(50L, branch, pt, classDate, GroupClass.State.OPEN);
        group.setMinParticipants(3);

        // Pre-start -> 409
        LocalDateTime beforeStart = LocalDateTime.of(classDate, LocalTime.of(9, 30));
        assertThatThrownBy(() -> service.requireCanAttend(group, beforeStart))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        // Started, unchecked, below minParticipants -> 409
        LocalDateTime afterStart = LocalDateTime.of(classDate, LocalTime.of(10, 15));
        when(assignments.existsByPtProfile_IdAndGymBranch_Id(20L, 10L)).thenReturn(true);
        when(sessions.countByGroupClass_IdAndStatusIn(eq(50L), any())).thenReturn(2L);

        assertThatThrownBy(() -> service.requireCanAttend(group, afterStart))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("tối thiểu")
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    @Test
    void requireCanAttend_startedAndViable_succeeds() {
        GymProfile gym = approvedGym(1L, "gym1");
        GymBranch branch = activeBranch(10L, gym, 20);
        PtProfile pt = activePt(20L, gym, "pt1");
        LocalDate classDate = LocalDate.of(2026, 12, 1);
        GroupClass group = groupClass(50L, branch, pt, classDate, GroupClass.State.OPEN);
        group.setMinParticipants(2);

        when(assignments.existsByPtProfile_IdAndGymBranch_Id(20L, 10L)).thenReturn(true);
        when(sessions.countByGroupClass_IdAndStatusIn(eq(50L), any())).thenReturn(2L);

        service.requireCanAttend(group, LocalDateTime.of(classDate, LocalTime.of(10, 5)));
    }

    // --- publicCatalog sort allowlist ---

    @Test
    void publicCatalog_unsupportedSort_rejectedWithValidationError() {
        Pageable badSort = PageRequest.of(0, 10, Sort.by("unknownField"));

        assertThatThrownBy(() -> service.publicCatalog(null, null, null, null, null, null, null, badSort))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Unsupported catalog sort")
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
    }

    @Test
    void publicCatalog_allowedSortProperties_mapsPriceToCatalogPrice() {
        Pageable priceSort = PageRequest.of(0, 10, Sort.by(Sort.Direction.ASC, "price"));
        TicketTypeRepository.CatalogEntry entry = mock(TicketTypeRepository.CatalogEntry.class);
        GymProfile gym = approvedGym(1L, "gym1");
        TicketType ticketType = groupTicketType(99L, gym, BigDecimal.valueOf(100_000), BigDecimal.ZERO);
        ticketType.setStatus(CatalogStatus.PUBLISHED);
        ticketType.setActive(true);
        when(entry.getTicketType()).thenReturn(ticketType);
        when(entry.getGroupClass()).thenReturn(null);

        when(ticketTypes.searchMarketplaceCatalog(anyBoolean(), anyBoolean(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(entry)));

        Page<MarketplaceTicketTypeResponse> page = service.publicCatalog(
                GroupClassService.CatalogKind.DAY, "HIIT", null, null, null, null, null, priceSort);

        ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(ticketTypes).searchMarketplaceCatalog(eq(true), eq(false), eq(TicketKind.DAY), eq("HIIT"),
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), pageableCaptor.capture());

        Sort usedSort = pageableCaptor.getValue().getSort();
        assertThat(usedSort.getOrderFor("catalogPrice")).isNotNull();
        assertThat(usedSort.getOrderFor("catalogPrice").getDirection()).isEqualTo(Sort.Direction.ASC);
        assertThat(usedSort.getOrderFor("id")).isNotNull();
        assertThat(page.getTotalElements()).isEqualTo(1);
    }
}
