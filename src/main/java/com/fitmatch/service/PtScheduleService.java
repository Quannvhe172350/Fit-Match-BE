package com.fitmatch.service;

import com.fitmatch.common.enums.*;
import com.fitmatch.entity.*;
import com.fitmatch.exception.*;
import com.fitmatch.repository.*;
import com.fitmatch.service.support.ShiftSlotResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** Schedule projection deliberately contains no customer, booking ID or leave reason. */
@Service @RequiredArgsConstructor @Transactional(readOnly=true)
public class PtScheduleService {
    private final PtProfileRepository profiles;
    private final PtAssignmentRepository branches;
    private final PtShiftAssignmentRepository shifts;
    private final PtLeaveRequestRepository leaves;
    private final TrainingSessionRepository sessions;
    private final SessionPtAddonRepository addons;
    private final ShiftSlotResolver resolver;
    public record Branch(Long id, String name) {}
    public record Window(LocalTime start, LocalTime end) {}
    public record Slot(LocalTime start, LocalTime end, String status) {}
    public record Day(LocalDate date, String status, List<Window> workingHours, List<Slot> slots) {}
    public record Schedule(Long ptId, Long branchId, String timezone, LocalDateTime updatedAt, List<Branch> branches, List<Day> days) {}

    public Schedule publicSchedule(Long id, Long branchId, LocalDate from, LocalDate to) {
        var pt=profiles.findByIdAndStatusAndGymProfile_VerificationStatusAndGymProfile_ActiveTrue(id,PtStatus.ACTIVE,VerificationStatus.APPROVED)
                .orElseThrow(() -> new ResourceNotFoundException("PT profile",id));
        return build(pt,branchId,from,to);
    }
    public Schedule ownSchedule(String username, Long branchId, LocalDate from, LocalDate to) {
        var pt=profiles.findByUser_Username(username).orElseThrow(() -> new ResourceNotFoundException("PT profile",username));
        return build(pt,branchId,from,to);
    }
    public Schedule gymSchedule(String username, Long id, Long branchId, LocalDate from, LocalDate to) {
        var pt=profiles.findByIdAndGymProfile_User_Username(id,username).orElseThrow(() -> new ResourceNotFoundException("PT profile",id));
        return build(pt,branchId,from,to);
    }
    private Schedule build(PtProfile pt, Long requestedBranch, LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from) || ChronoUnit.DAYS.between(from,to) >= 92) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,"Khoảng lịch phải từ 1 đến 92 ngày");
        }
        List<Branch> options=branches.findByPtProfile_Id(pt.getId()).stream().filter(PtAssignment::isActive)
                .map(PtAssignment::getGymBranch).filter(Objects::nonNull).filter(GymBranch::isActive)
                .map(b -> new Branch(b.getId(),b.getName())).distinct().sorted(Comparator.comparing(Branch::id)).toList();
        Long branchId=requestedBranch == null ? options.stream().map(Branch::id).findFirst().orElse(null) : requestedBranch;
        if (branchId != null && options.stream().noneMatch(b -> b.id().equals(branchId))) {
            throw new ResourceNotFoundException("PT branch",branchId);
        }
        LocalDateTime now=LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        List<PtShiftAssignment> roster=branchId == null ? List.of() : shifts.findActiveByPtsAndBranchBetween(List.of(pt.getId()),branchId,from,to);
        var approved=leaves.findOverlapping(pt.getId(),Set.of(LeaveStatus.APPROVED),from,to);
        var booked=sessions.findByPtProfile_IdInAndSessionDateBetweenAndStatusIn(List.of(pt.getId()),from,to,
                Set.of(SessionStatus.SCHEDULED,SessionStatus.DONE));
        var held=addons.findByPtProfile_IdInAndSessionDateBetweenAndStatusAndHoldExpiresAtAfter(
                List.of(pt.getId()),from,to,PtAddonStatus.PENDING_PAYMENT,now);
        List<Day> days=new ArrayList<>();
        for (LocalDate date=from; !date.isAfter(to); date=date.plusDays(1)) {
            final LocalDate day=date;
            var work=roster.stream().filter(r -> r.getWorkDate().equals(day)).map(PtShiftAssignment::getGymShift).distinct().toList();
            var windows=work.stream().map(s -> new Window(s.getStartTime(),s.getEndTime())).toList();
            Map<String,Slot> result=new LinkedHashMap<>();
            for (var shift:work) for (var slot:resolver.slotsOf(shift)) {
                String status="FREE";
                if (pt.getStatus()!=PtStatus.ACTIVE || !day.atTime(slot.start()).isAfter(now)) status="UNAVAILABLE";
                if (booked.stream().filter(s -> s.getSessionDate().equals(day)).anyMatch(s -> s.getPtSlotStart()!=null
                        && resolver.overlaps(slot.start(),slot.end(),s.getPtSlotStart(),s.getPtSlotEnd()==null?LocalTime.MAX:s.getPtSlotEnd()))) status="BUSY";
                if (held.stream().filter(a -> a.getSessionDate().equals(day)).anyMatch(a -> resolver.overlaps(slot.start(),slot.end(),a.getSlotStart(),a.getSlotEnd()))) status="HELD";
                if (resolver.anyLeaveCovers(approved,day,slot.start(),slot.end(),shift)) status="LEAVE";
                result.put(slot.start()+"|"+slot.end(),new Slot(slot.start(),slot.end(),status));
            }
            boolean fullDayLeave=approved.stream().anyMatch(l -> l.getScope()==LeaveScope.FULL_DAY
                    && !day.isBefore(l.getFromDate()) && !day.isAfter(l.getToDate()));
            days.add(new Day(day,fullDayLeave?"LEAVE":work.isEmpty()?"NO_SCHEDULE":"WORKING",windows,
                    result.values().stream().sorted(Comparator.comparing(Slot::start)).toList()));
        }
        return new Schedule(pt.getId(),branchId,"Asia/Ho_Chi_Minh",now,options,days);
    }
}
