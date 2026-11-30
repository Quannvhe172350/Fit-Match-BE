package com.fitmatch.service.support;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.entity.TrainingSession;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.repository.GymBranchRepository;
import com.fitmatch.repository.SessionPtAddonRepository;
import com.fitmatch.repository.TrainingSessionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalTime;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

@Component
@RequiredArgsConstructor
public class BranchCapacityValidator {
    private final GymBranchRepository branchRepository;
    private final TrainingSessionRepository sessionRepository;
    private final SessionPtAddonRepository addonRepository;

    // Call after PT locks and before saving, within the booking transaction.
    public void assertAvailable(TrainingSession candidate) {
        assertAvailable(candidate, startOf(candidate), endOf(candidate));
    }

    public void assertAvailable(TrainingSession candidate, LocalTime start, LocalTime end) {
        Long branchId = candidate.getGymBranch().getId();
        var branch = branchRepository.lockById(branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Branch", branchId));
        if (!branch.isActive()) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Branch is inactive");
        }
        Integer capacity = branch.getCapacity();
        if (capacity == null) return;

        var sessions = sessionRepository
                .findByGymBranch_IdAndSessionDateBetweenAndStatusInOrderBySessionDateAscPtSlotStartAsc(
                        branchId, candidate.getSessionDate(), candidate.getSessionDate(),
                        List.of(SessionStatus.SCHEDULED, SessionStatus.DONE));
        var existing = new ArrayList<>(sessions.stream()
                .filter(session -> candidate.getId() == null || !Objects.equals(session.getId(), candidate.getId()))
                .toList());
        var now = LocalDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        for (var order : sessionRepository.pendingGroupCapacity(branchId, candidate.getSessionDate(), now)) {
            var group = order.getTicket().getGroupClass();
            existing.add(TrainingSession.builder().ptSlotStart(group.getStartTime()).ptSlotEnd(group.getEndTime()).build());
        }
        var holds = addonRepository.findActiveExtensionHolds(branchId, candidate.getSessionDate(), now);
        for (var hold : holds) {
            if (!Objects.equals(candidate.getId(), hold.getSession().getId())) {
                existing.add(TrainingSession.builder().ptSlotStart(hold.getSlotStart()).ptSlotEnd(hold.getSlotEnd()).build());
            }
        }
        if (fullIntervals(existing, capacity).stream().anyMatch(window -> window.overlaps(start, end))) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Branch capacity exceeded for the selected time");
        }
    }

    private static LocalTime startOf(TrainingSession session) {
        return session.getPtSlotStart() == null ? LocalTime.MIN : session.getPtSlotStart();
    }

    private static LocalTime endOf(TrainingSession session) {
        return session.getPtSlotEnd() == null ? LocalTime.MAX : session.getPtSlotEnd();
    }

    public static List<FullInterval> fullIntervals(List<TrainingSession> sessions, int capacity) {
        var occupancy = new TreeMap<LocalTime, Integer>();
        for (var session : sessions) {
            occupancy.merge(startOf(session), 1, Integer::sum);
            occupancy.merge(endOf(session), -1, Integer::sum);
        }
        var intervals = new ArrayList<FullInterval>();
        int occupied = 0;
        LocalTime fullFrom = null;
        for (var event : occupancy.entrySet()) {
            occupied += event.getValue();
            if (occupied >= capacity && fullFrom == null) {
                fullFrom = event.getKey();
            } else if (occupied < capacity && fullFrom != null) {
                intervals.add(new FullInterval(fullFrom, event.getKey()));
                fullFrom = null;
            }
        }
        return intervals;
    }

    public record FullInterval(LocalTime start, LocalTime end) {
        public boolean overlaps(LocalTime otherStart, LocalTime otherEnd) {
            return start.isBefore(otherEnd) && otherStart.isBefore(end);
        }
    }
}
