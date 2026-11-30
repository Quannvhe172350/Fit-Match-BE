package com.fitmatch.dto.ticket;

import com.fitmatch.entity.GroupClass;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;

public record GroupClassResponse(
        Long id, Long branchId, String branchName, Long ptId, String ptName,
        String name, LocalDate date, LocalTime startTime, LocalTime endTime, int durationMinutes,
        BigDecimal price, int capacity, long seatsLeft, GroupClass.State state, boolean editable, boolean deletable,
        String description, BigDecimal ticketPrice, BigDecimal ptPrice, int minParticipants, long confirmedParticipants) {

    public static GroupClassResponse of(GroupClass group, long occupied, long confirmed, boolean editable, boolean deletable) {
        var type = group.getTicketType();
        BigDecimal ptPrice = type.getPtSurchargePerDay() == null ? BigDecimal.ZERO : type.getPtSurchargePerDay();
        return new GroupClassResponse(group.getId(), group.getGymBranch().getId(), group.getGymBranch().getName(),
                group.getPtProfile().getId(), group.getPtProfile().getDisplayName(),
                group.getClassName(), group.getClassDate(), group.getStartTime(), group.getEndTime(),
                group.getDurationMinutes(), group.getSeatPrice(), group.getCapacity(),
                Math.max(0, group.getCapacity() - occupied), group.getState(), editable, deletable,
                type.getDescription(), type.getPrice(), ptPrice, group.getMinParticipants(), confirmed);
    }
}
