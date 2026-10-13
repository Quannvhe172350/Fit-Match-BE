package com.fitmatch.service;

import com.fitmatch.entity.GymShift;
import com.fitmatch.service.support.ShiftSlotResolver;
import org.junit.jupiter.api.Test;
import java.time.LocalTime;
import static org.assertj.core.api.Assertions.assertThat;

class ShiftSlotResolverBoundaryTest {
    private final ShiftSlotResolver resolver=new ShiftSlotResolver();
    private final GymShift shift=GymShift.builder().startTime(LocalTime.of(22,0)).endTime(LocalTime.of(23,0)).slotMinutes(60).build();
    @Test void lastSlotNeverWrapsIntoNextDay() {
        var slots=resolver.slotsOf(shift);
        assertThat(slots).hasSize(1);
        assertThat(slots.getFirst().start()).isEqualTo(LocalTime.of(22,0));
        assertThat(slots.getFirst().end()).isEqualTo(LocalTime.of(23,0));
    }
    @Test void startAtOrAfterShiftEndCannotWrapToMidnight() {
        assertThat(resolver.slotEndOrNull(shift,LocalTime.of(23,0))).isNull();
        assertThat(resolver.slotEndOrNull(shift,LocalTime.of(23,30))).isNull();
    }
}
