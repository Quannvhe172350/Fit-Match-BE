package com.fitmatch.service;

import com.fitmatch.common.enums.AttendanceStatus;
import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.dto.ticket.AttendanceRequest;
import com.fitmatch.dto.ticket.TrainingSessionResponse;
import com.fitmatch.entity.GroupClass;
import com.fitmatch.entity.GymBranch;
import com.fitmatch.entity.GymProfile;
import com.fitmatch.entity.PtProfile;
import com.fitmatch.entity.Ticket;
import com.fitmatch.entity.TrainingSession;
import com.fitmatch.entity.User;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.repository.TrainingSessionRepository;
import com.fitmatch.service.support.GymProfileResolver;
import com.fitmatch.service.support.NotificationDispatcher;
import com.fitmatch.service.support.SessionLifecycle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SessionRecordServiceTest {

    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");

    @Mock private TrainingSessionRepository sessions;
    @Mock private SessionPtAddonService addonService;
    @Mock private GymProfileResolver gyms;
    @Mock private SessionLifecycle lifecycle;
    @Mock private NotificationDispatcher notificationDispatcher;
    @Mock private GroupClassService groupClasses;
    @InjectMocks private SessionRecordService service;

    private User user(String username) {
        return User.builder().username(username).email(username + "@fitmatch.local").passwordHash("h").build();
    }

    private TrainingSession ptSession(Long id, String customerUsername, String ptUsername, LocalDate date) {
        GymProfile gym = GymProfile.builder().id(1L).user(user("gym1")).gymName("Fit Gym").build();
        GymBranch branch = GymBranch.builder().id(2L).gymProfile(gym).name("Main Branch").build();
        PtProfile pt = PtProfile.builder().id(3L).user(user(ptUsername)).displayName("Coach").gymProfile(gym).build();
        Ticket ticket = Ticket.builder().id(4L).customer(user(customerUsername))
                .gymProfile(gym).gymBranch(branch).build();
        return TrainingSession.builder()
                .id(id)
                .ticket(ticket)
                .gymBranch(branch)
                .ptProfile(pt)
                .dayIndex(1)
                .sessionDate(date)
                .ptSlotStart(LocalTime.MIN)
                .ptSlotEnd(LocalTime.MAX)
                .status(SessionStatus.SCHEDULED)
                .build();
    }

    @Test
    void customerQrOnlyChecksInItsSessionOnceAndOnlyForOwningGym() {
        TrainingSession session = ptSession(10L, "cust1", "pt1", LocalDate.now(VIETNAM));
        session.setPtProfile(null);
        session.getTicket().setStatus(com.fitmatch.common.enums.TicketStatus.ACTIVE);
        when(sessions.findByIdAndTicket_Customer_Username(10L, "cust1")).thenReturn(Optional.of(session));
        when(sessions.findByIdAndTicket_GymProfile_User_Username(10L, "gym1")).thenReturn(Optional.of(session));

        when(sessions.findByIdAndTicket_GymProfile_User_Username(10L, "otherGym")).thenReturn(Optional.empty());

        var qr = service.issueQr("cust1", 10L);
        var refreshedQr = service.issueQr("cust1", 10L);
        assertThat(session.getAttendanceQrHash()).doesNotContain(refreshedQr.code());
        assertThatThrownBy(() -> service.confirmQr("otherGym", 10L, refreshedQr.code()))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.confirmQr("gym1", 10L, qr.code()))
                .hasMessageContaining("không hợp lệ");
        assertThat(service.confirmQr("gym1", 10L, refreshedQr.code()).getAttendanceStatus())
                .isEqualTo(AttendanceStatus.PRESENT);
        assertThat(session.getAttendanceQrHash()).isNull();
        assertThatThrownBy(() -> service.confirmQr("gym1", 10L, refreshedQr.code()))
                .isInstanceOf(BusinessException.class);
    }

    // --- checkIn / checkOut ---

    @Test
    void checkIn_todayScheduledPtSession_recordsPresenceAndIsIdempotent() {
        TrainingSession session = ptSession(10L, "cust1", "pt1", LocalDate.now(VIETNAM));
        when(sessions.findByIdAndTicket_GymProfile_User_Username(10L, "gym1")).thenReturn(Optional.of(session));

        TrainingSessionResponse first = service.checkIn("gym1", 10L, true);
        assertThat(first.getCheckedInAt()).isNotNull();
        assertThat(first.getAttendanceStatus()).isEqualTo(AttendanceStatus.PRESENT);
        assertThat(first.getAttendanceRecordedBy()).isEqualTo("gym1");
        verify(gyms).requireApprovedGym("gym1");
        verify(addonService).lockForMutation(session);
        verify(lifecycle).recordNote(session, "Customer check-in recorded by gym1");

        // Second call returns immediately without another lifecycle note
        TrainingSessionResponse second = service.checkIn("gym1", 10L, true);
        assertThat(second.getCheckedInAt()).isEqualTo(first.getCheckedInAt());
        verify(lifecycle).recordNote(eq(session), anyString());
    }

    @Test
    void checkIn_groupClass_enforcesRequireCanAttend() {
        TrainingSession session = ptSession(10L, "cust1", "pt1", LocalDate.now(VIETNAM));
        GroupClass group = GroupClass.builder().id(77L).className("HIIT").build();
        session.setGroupClass(group);

        when(sessions.findByIdAndPtProfile_User_Username(10L, "pt1")).thenReturn(Optional.of(session));
        doThrow(new BusinessException(ErrorCode.INVALID_STATE, "Lớp chưa đủ số học viên tối thiểu"))
                .when(groupClasses).requireCanAttend(eq(group), any(LocalDateTime.class));

        assertThatThrownBy(() -> service.checkIn("pt1", 10L, false))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
        assertThat(session.getCheckedInAt()).isNull();
        verify(lifecycle, never()).recordNote(any(), anyString());
    }

    @Test
    void checkOut_beforeCheckIn_orAbsent_orBeforeSlotStart_rejected() {
        TrainingSession notCheckedIn = ptSession(10L, "cust1", "pt1", LocalDate.now(VIETNAM));
        when(sessions.findByIdAndPtProfile_User_Username(10L, "pt1")).thenReturn(Optional.of(notCheckedIn));

        assertThatThrownBy(() -> service.checkOut("pt1", 10L, false))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        // Checked in, but marked ABSENT
        notCheckedIn.setCheckedInAt(LocalDateTime.now(VIETNAM).minusMinutes(5));
        notCheckedIn.setAttendanceStatus(AttendanceStatus.ABSENT);
        assertThatThrownBy(() -> service.checkOut("pt1", 10L, false))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        // Checked in & PRESENT, but slot hasn't started yet
        notCheckedIn.setAttendanceStatus(AttendanceStatus.PRESENT);
        notCheckedIn.setPtSlotStart(LocalTime.MAX);
        assertThatThrownBy(() -> service.checkOut("pt1", 10L, false))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    @Test
    void checkOut_validSession_succeedsAndIsIdempotent() {
        TrainingSession session = ptSession(10L, "cust1", "pt1", LocalDate.now(VIETNAM));
        session.setCheckedInAt(LocalDateTime.now(VIETNAM).minusMinutes(10));
        session.setAttendanceStatus(AttendanceStatus.PRESENT);
        when(sessions.findByIdAndTicket_GymProfile_User_Username(10L, "gym1")).thenReturn(Optional.of(session));

        TrainingSessionResponse first = service.checkOut("gym1", 10L, true);
        assertThat(first.getCheckedOutAt()).isNotNull();
        assertThat(first.getCheckedOutBy()).isEqualTo("gym1");
        verify(lifecycle).recordNote(session, "Customer check-out confirmed by gym1");

        TrainingSessionResponse second = service.checkOut("gym1", 10L, true);
        assertThat(second.getCheckedOutAt()).isEqualTo(first.getCheckedOutAt());
        verify(lifecycle).recordNote(eq(session), anyString());
    }

    // --- attendance ---

    @Test
    void attendance_unrecordedStatus_rejected() {
        TrainingSession session = ptSession(10L, "cust1", "pt1", LocalDate.now(VIETNAM).minusDays(1));
        when(sessions.findByIdAndTicket_GymProfile_User_Username(10L, "gym1")).thenReturn(Optional.of(session));

        assertThatThrownBy(() -> service.attendance("gym1", 10L,
                new AttendanceRequest(AttendanceStatus.UNRECORDED, "reset")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
        verifyNoInteractions(notificationDispatcher);
    }

    @Test
    void attendance_absentBeforePtSlotEnd_rejected() {
        TrainingSession session = ptSession(10L, "cust1", "pt1", LocalDate.now(VIETNAM));
        session.setPtSlotStart(LocalTime.MIN);
        session.setPtSlotEnd(LocalTime.MAX);
        when(sessions.findByIdAndTicket_GymProfile_User_Username(10L, "gym1")).thenReturn(Optional.of(session));

        assertThatThrownBy(() -> service.attendance("gym1", 10L,
                new AttendanceRequest(AttendanceStatus.ABSENT, "Did not arrive")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
        verifyNoInteractions(notificationDispatcher);
    }

    @Test
    void attendance_notifiesOnlyWhenStatusOrRecorderChanges_andEnforcesGroupClassGuard() {
        TrainingSession session = ptSession(10L, "cust1", "pt1", LocalDate.now(VIETNAM));
        GroupClass group = GroupClass.builder().id(77L).className("HIIT").build();
        session.setGroupClass(group);
        when(sessions.findByIdAndTicket_GymProfile_User_Username(10L, "gym1")).thenReturn(Optional.of(session));

        // First record: UNRECORDED -> PRESENT -> notifies
        TrainingSessionResponse first = service.attendance("gym1", 10L,
                new AttendanceRequest(AttendanceStatus.PRESENT, " Arrived on time "));
        assertThat(first.getAttendanceStatus()).isEqualTo(AttendanceStatus.PRESENT);
        assertThat(first.getAttendanceReason()).isEqualTo("Arrived on time");
        verify(groupClasses).requireCanAttend(eq(group), any(LocalDateTime.class));
        verify(notificationDispatcher).sessionAttendanceRecorded(session, false);

        // Repeat same status by same gym -> does NOT notify again
        service.attendance("gym1", 10L, new AttendanceRequest(AttendanceStatus.PRESENT, "Updated note"));
        verify(notificationDispatcher).sessionAttendanceRecorded(session, false);
    }

    // --- note ---

    @Test
    void note_customerAndPtAuthorization_andBlankToClear() {
        TrainingSession session = ptSession(10L, "cust1", "pt1", LocalDate.now(VIETNAM));
        when(sessions.findByIdAndTicket_Customer_Username(10L, "cust1")).thenReturn(Optional.of(session));
        when(sessions.findByIdAndTicket_Customer_Username(10L, "pt1")).thenReturn(Optional.empty());
        when(sessions.findByIdAndPtProfile_User_Username(10L, "pt1")).thenReturn(Optional.of(session));

        // Customer sets and then clears note
        service.note("cust1", 10L, "  Bring knee sleeve  ");
        assertThat(session.getCustomerNote()).isEqualTo("Bring knee sleeve");
        assertThat(session.getPtNote()).isNull();

        service.note("cust1", 10L, "   ");
        assertThat(session.getCustomerNote()).isEmpty();

        // PT sets and then clears note
        service.note("pt1", 10L, "  Focus on mobility ");
        assertThat(session.getPtNote()).isEqualTo("Focus on mobility");

        service.note("pt1", 10L, "  ");
        assertThat(session.getPtNote()).isEmpty();

        // Unauthorized user rejected
        when(sessions.findByIdAndTicket_Customer_Username(10L, "stranger")).thenReturn(Optional.empty());
        when(sessions.findByIdAndPtProfile_User_Username(10L, "stranger")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.note("stranger", 10L, "hi"))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
