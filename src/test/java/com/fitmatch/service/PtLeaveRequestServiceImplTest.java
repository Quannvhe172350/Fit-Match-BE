package com.fitmatch.service;

import com.fitmatch.common.enums.LeaveScope;
import com.fitmatch.common.enums.LeaveStatus;
import com.fitmatch.common.enums.LeaveType;
import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.dto.pt.PtLeaveRequestCreate;
import com.fitmatch.entity.GroupClass;
import com.fitmatch.entity.GymProfile;
import com.fitmatch.entity.PtLeaveRequest;
import com.fitmatch.entity.PtProfile;
import com.fitmatch.entity.TrainingSession;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.repository.PtLeaveRequestRepository;
import com.fitmatch.repository.PtProfileRepository;
import com.fitmatch.repository.PtShiftAssignmentRepository;
import com.fitmatch.repository.TrainingSessionRepository;
import com.fitmatch.service.impl.PtLeaveRequestServiceImpl;
import com.fitmatch.service.support.NotificationDispatcher;
import com.fitmatch.service.support.PrivateDocumentAccess;
import com.fitmatch.service.support.SessionSchedulingValidator;
import com.fitmatch.service.support.ShiftSlotResolver;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PtLeaveRequestServiceImplTest {
    @Mock private PtLeaveRequestRepository leaves;
    @Mock private PtProfileRepository trainers;
    @Mock private PtShiftAssignmentRepository shifts;
    @Mock private TrainingSessionRepository sessions;
    @Mock private PrivateDocumentAccess documents;
    @Mock private EntityManager entityManager;
    @Mock private NotificationDispatcher notifications;
    @Spy private ShiftSlotResolver slots;
    @InjectMocks private PtLeaveRequestServiceImpl service;

    private final LocalDate date = LocalDate.now(SessionSchedulingValidator.SCHEDULING_ZONE).plusDays(2);
    private final LocalTime start = LocalTime.of(17, 0);
    private final LocalTime end = start.plusHours(1);
    private final PtProfile trainer = PtProfile.builder().id(4L).gymProfile(GymProfile.builder().build()).build();
    private final PtLeaveRequest leave = PtLeaveRequest.builder().id(31L).ptProfile(trainer)
            .status(LeaveStatus.PENDING).scope(LeaveScope.FULL_DAY).fromDate(date).toDate(date).build();

    @BeforeEach
    void setUp() {
        // trainer lock is stubbed per test that exercises submit/approve
    }

    private void stubTrainerLock() {
        when(trainers.lockById(4L)).thenReturn(Optional.of(trainer));
    }

    @Test
    void busyRequestIsPendingUntilGymChecksForConflicts() {
        stubTrainerLock();
        when(trainers.findByUser_Username("pt")).thenReturn(Optional.of(trainer));
        when(leaves.save(any())).thenAnswer(call -> call.getArgument(0));
        var request = PtLeaveRequestCreate.builder().type(LeaveType.BUSY).scope(LeaveScope.FULL_DAY)
                .fromDate(date).toDate(date).reason("Personal appointment").build();

        assertThat(service.submit("pt", request).getStatus()).isEqualTo(LeaveStatus.PENDING);
    }

    @Test
    void personalBookingBlocksApprovalUntilItIsResolved() {
        stubTrainerLock();
        when(leaves.findByIdAndGymProfile_User_Username(31L, "gym")).thenReturn(Optional.of(leave));
        var booking = TrainingSession.builder().sessionDate(date).ptSlotStart(start).ptSlotEnd(end).build();
        when(sessions.findByPtProfile_IdAndSessionDateAndStatusIn(4L, date, List.of(SessionStatus.SCHEDULED)))
                .thenReturn(List.of(booking), List.of());

        assertThatThrownBy(() -> service.approve("gym", 31L))
                .isInstanceOf(BusinessException.class).hasMessageContaining("buổi PT đã đặt");
        assertThat(leave.getStatus()).isEqualTo(LeaveStatus.PENDING);
        verify(leaves, never()).saveAndFlush(any());

        assertThat(service.approve("gym", 31L).getStatus()).isEqualTo(LeaveStatus.APPROVED);
    }

    @Test
    void shiftLeaveBlocksABookingThatExtendsFromThePreviousShift() {
        stubTrainerLock();
        var branch = com.fitmatch.entity.GymBranch.builder().id(3L).build();
        var afternoon = com.fitmatch.entity.GymShift.builder().id(5L).gymBranch(branch)
                .startTime(LocalTime.NOON).endTime(LocalTime.of(17, 0)).build();
        leave.setScope(LeaveScope.SHIFT);
        leave.getShifts().add(afternoon);
        when(leaves.findByIdAndGymProfile_User_Username(31L, "gym")).thenReturn(Optional.of(leave));
        var booking = TrainingSession.builder().gymBranch(branch).sessionDate(date)
                .ptSlotStart(LocalTime.of(11, 0)).ptSlotEnd(LocalTime.of(13, 0)).build();
        when(sessions.findByPtProfile_IdAndSessionDateAndStatusIn(4L, date, List.of(SessionStatus.SCHEDULED)))
                .thenReturn(List.of(booking));

        assertThatThrownBy(() -> service.approve("gym", 31L))
                .isInstanceOf(BusinessException.class).hasMessageContaining("buổi PT đã đặt");
        assertThat(leave.getStatus()).isEqualTo(LeaveStatus.PENDING);
    }

    @Test
    void groupClassBlocksApproval() {
        stubTrainerLock();
        when(leaves.findByIdAndGymProfile_User_Username(31L, "gym")).thenReturn(Optional.of(leave));
        when(sessions.occupyingGroupClasses(List.of(4L), date, date))
                .thenReturn(List.of(GroupClass.builder().classDate(date).startTime(start).endTime(end).build()));

        assertThatThrownBy(() -> service.approve("gym", 31L))
                .isInstanceOf(BusinessException.class).hasMessageContaining("lớp nhóm");
        assertThat(leave.getStatus()).isEqualTo(LeaveStatus.PENDING);
        verify(leaves, never()).saveAndFlush(any());
    }

    @Test
    void multiShiftLeaveConflictsWhenBookingOverlapsAnySelectedShift() {
        stubTrainerLock();
        var branch = com.fitmatch.entity.GymBranch.builder().id(3L).build();
        var morning = com.fitmatch.entity.GymShift.builder().id(5L).gymBranch(branch)
                .startTime(LocalTime.of(7, 0)).endTime(LocalTime.of(12, 0)).build();
        var afternoon = com.fitmatch.entity.GymShift.builder().id(6L).gymBranch(branch)
                .startTime(LocalTime.of(13, 0)).endTime(LocalTime.of(18, 0)).build();
        leave.setScope(LeaveScope.SHIFT);
        leave.getShifts().addAll(List.of(morning, afternoon));
        when(leaves.findByIdAndGymProfile_User_Username(31L, "gym")).thenReturn(Optional.of(leave));
        var afternoonBooking = TrainingSession.builder().gymBranch(branch).sessionDate(date)
                .ptSlotStart(LocalTime.of(14, 0)).ptSlotEnd(LocalTime.of(15, 0)).build();
        when(sessions.findByPtProfile_IdAndSessionDateAndStatusIn(4L, date, List.of(SessionStatus.SCHEDULED)))
                .thenReturn(List.of(afternoonBooking));

        assertThatThrownBy(() -> service.approve("gym", 31L))
                .isInstanceOf(BusinessException.class).hasMessageContaining("buổi PT đã đặt");
        assertThat(leave.getStatus()).isEqualTo(LeaveStatus.PENDING);
        verify(leaves, never()).saveAndFlush(any());
    }

    @Test
    void cancel_pendingLeave_setsCancelled() {
        when(leaves.findByIdAndPtProfile_User_Username(31L, "pt")).thenReturn(Optional.of(leave));
        when(leaves.save(any())).thenAnswer(i -> i.getArgument(0));

        var res = service.cancel("pt", 31L);

        assertThat(res.getStatus()).isEqualTo(LeaveStatus.CANCELLED);
        verify(entityManager).refresh(leave, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        verify(leaves).save(leave);
    }

    @Test
    void cancel_nonPendingLeave_throwsInvalidState() {
        leave.setStatus(LeaveStatus.APPROVED);
        when(leaves.findByIdAndPtProfile_User_Username(31L, "pt")).thenReturn(Optional.of(leave));

        assertThatThrownBy(() -> service.cancel("pt", 31L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(com.fitmatch.common.enums.ErrorCode.INVALID_STATE);
        verify(leaves, never()).save(any());
    }

    @Test
    void reject_pendingLeave_setsRejectedRecordsReasonAndNotifies() {
        var ptUser = com.fitmatch.entity.User.builder().id(8L).username("pt").build();
        trainer.setUser(ptUser);
        when(leaves.findByIdAndGymProfile_User_Username(31L, "gym")).thenReturn(Optional.of(leave));
        when(leaves.save(any())).thenAnswer(i -> i.getArgument(0));

        var res = service.reject("gym", 31L, "Thiếu nhân sự");

        assertThat(res.getStatus()).isEqualTo(LeaveStatus.REJECTED);
        assertThat(leave.getRejectReason()).isEqualTo("Thiếu nhân sự");
        assertThat(leave.getReviewedBy()).isEqualTo("gym");
        assertThat(leave.getReviewedAt()).isNotNull();
        verify(leaves).save(leave);
        verify(notifications).ptLeaveRejected(ptUser, leave, "Thiếu nhân sự");
    }

    @Test
    void reject_alreadyReviewedLeave_throwsInvalidState() {
        leave.setStatus(LeaveStatus.REJECTED);
        when(leaves.findByIdAndGymProfile_User_Username(31L, "gym")).thenReturn(Optional.of(leave));

        assertThatThrownBy(() -> service.reject("gym", 31L, "Lặp"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(com.fitmatch.common.enums.ErrorCode.INVALID_STATE);
        verify(notifications, never()).ptLeaveRejected(any(), any(), any());
    }
}
