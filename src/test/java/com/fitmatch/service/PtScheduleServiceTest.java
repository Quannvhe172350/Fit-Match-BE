package com.fitmatch.service;

import com.fitmatch.common.enums.*;
import com.fitmatch.entity.*;
import com.fitmatch.repository.*;
import com.fitmatch.service.support.ShiftSlotResolver;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class) @MockitoSettings(strictness=Strictness.LENIENT)
class PtScheduleServiceTest {
    @Mock PtProfileRepository profiles;
    @Mock PtAssignmentRepository branches;
    @Mock PtShiftAssignmentRepository shifts;
    @Mock PtLeaveRequestRepository leaves;
    @Mock TrainingSessionRepository sessions;
    @Mock SessionPtAddonRepository addons;
    @Spy ShiftSlotResolver resolver=new ShiftSlotResolver();
    @InjectMocks PtScheduleService service;
    LocalDate date=LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).plusDays(3);
    GymShift shift;
    @BeforeEach void setup() {
        var pt=PtProfile.builder().id(11L).status(PtStatus.ACTIVE).build();
        var branch=GymBranch.builder().id(22L).name("Branch A").active(true).build();
        when(profiles.findByIdAndStatusAndGymProfile_VerificationStatusAndGymProfile_ActiveTrue(11L,PtStatus.ACTIVE,VerificationStatus.APPROVED))
                .thenReturn(Optional.of(pt));
        when(branches.findByPtProfile_Id(11L)).thenReturn(List.of(PtAssignment.builder().ptProfile(pt).gymBranch(branch).active(true).build()));
        shift=GymShift.builder().id(1L).gymBranch(branch).startTime(LocalTime.of(8,0)).endTime(LocalTime.of(10,0)).slotMinutes(60).active(true).build();
        when(shifts.findActiveByPtsAndBranchBetween(any(),any(),any(),any())).thenReturn(List.of(
                PtShiftAssignment.builder().gymShift(shift).workDate(date).active(true).build()));
    }
    @Test void workingFreeAndUnassignedDaysAreDistinct() {
        var data=service.publicSchedule(11L,null,date,date.plusDays(1));
        assertThat(data.branchId()).isEqualTo(22L); assertThat(data.timezone()).isEqualTo("Asia/Ho_Chi_Minh");
        assertThat(data.days().getFirst().status()).isEqualTo("WORKING");
        assertThat(data.days().getFirst().slots()).extracting(PtScheduleService.Slot::status).containsOnly("FREE");
        assertThat(data.days().getLast().status()).isEqualTo("NO_SCHEDULE");
    }
    @Test void overlappingBookingAtAnotherBranchBlocksPtWithoutCustomerDetails() throws Exception {
        when(sessions.findByPtProfile_IdInAndSessionDateBetweenAndStatusIn(any(),any(),any(),any())).thenReturn(List.of(
                TrainingSession.builder().id(999L).sessionDate(date).ptSlotStart(LocalTime.of(8,30)).ptSlotEnd(LocalTime.of(9,30))
                        .ticket(Ticket.builder().customer(User.builder().fullName("PRIVATE_CUSTOMER").build()).build()).build()));
        var data=service.publicSchedule(11L,22L,date,date);
        assertThat(data.days().getFirst().slots()).extracting(PtScheduleService.Slot::status).containsOnly("BUSY");
        String json=new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().writeValueAsString(data);
        assertThat(json).doesNotContain("PRIVATE_CUSTOMER","customerName","sessionId","ticketId","reason");
    }
    @Test void approvedLeaveIsVisibleRatherThanSilentlyRemovingSlots() {
        when(leaves.findOverlapping(any(),any(),any(),any())).thenReturn(List.of(PtLeaveRequest.builder()
                .scope(LeaveScope.FULL_DAY).fromDate(date).toDate(date).status(LeaveStatus.APPROVED).build()));
        var data=service.publicSchedule(11L,22L,date,date);
        assertThat(data.days().getFirst().status()).isEqualTo("LEAVE");
        assertThat(data.days().getFirst().slots()).extracting(PtScheduleService.Slot::status).containsOnly("LEAVE");
    }
    @Test void paymentHoldBlocksOnlyItsOverlappingInterval() {
        when(addons.findByPtProfile_IdInAndSessionDateBetweenAndStatusAndHoldExpiresAtAfter(any(),any(),any(),any(),any()))
                .thenReturn(List.of(SessionPtAddon.builder().sessionDate(date).slotStart(LocalTime.of(8,0)).slotEnd(LocalTime.of(9,0)).build()));
        var data=service.publicSchedule(11L,22L,date,date);
        assertThat(data.days().getFirst().slots()).extracting(PtScheduleService.Slot::status).containsExactly("HELD","FREE");
    }
    @Test void unrelatedBranchAndGymAreRejected() {
        assertThatThrownBy(() -> service.publicSchedule(11L,999L,date,date)).isInstanceOf(com.fitmatch.exception.ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.gymSchedule("other",11L,22L,date,date)).isInstanceOf(com.fitmatch.exception.ResourceNotFoundException.class);
    }
    @Test void excessiveRangeIsRejected() {
        assertThatThrownBy(() -> service.publicSchedule(11L,22L,date,date.plusDays(92))).isInstanceOf(com.fitmatch.exception.BusinessException.class);
    }
}
