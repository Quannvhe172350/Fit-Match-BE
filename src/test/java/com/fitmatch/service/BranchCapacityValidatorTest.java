package com.fitmatch.service;

import com.fitmatch.entity.GymBranch;
import com.fitmatch.entity.SessionPtAddon;
import com.fitmatch.entity.TrainingSession;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.repository.GymBranchRepository;
import com.fitmatch.repository.TrainingSessionRepository;
import com.fitmatch.service.support.BranchCapacityValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BranchCapacityValidatorTest {
    @Mock GymBranchRepository branches;
    @Mock TrainingSessionRepository sessions;
    @Mock com.fitmatch.repository.SessionPtAddonRepository addons;
    @InjectMocks BranchCapacityValidator validator;

    private TrainingSession session(Long id, String start, String end) {
        return TrainingSession.builder().id(id).gymBranch(GymBranch.builder().id(1L).capacity(1).build())
                .sessionDate(LocalDate.now().plusDays(2))
                .ptSlotStart(start == null ? null : LocalTime.parse(start))
                .ptSlotEnd(end == null ? null : LocalTime.parse(end)).build();
    }

    private void existing(TrainingSession existing) {
        when(branches.lockById(1L)).thenReturn(Optional.of(existing.getGymBranch()));
        when(sessions.findByGymBranch_IdAndSessionDateBetweenAndStatusInOrderBySessionDateAscPtSlotStartAsc(
                eq(1L), any(), any(), any())).thenReturn(List.of(existing));
    }

    @Test void overlappingTrainersCannotExceedCapacity() {
        existing(session(1L, "08:00", "09:00"));
        assertThatThrownBy(() -> validator.assertAvailable(session(null, "08:30", "09:30")))
                .isInstanceOf(BusinessException.class);
    }

    @Test void adjacentSlotsDoNotOverlap() {
        existing(session(1L, "08:00", "09:00"));
        assertThatCode(() -> validator.assertAvailable(session(null, "09:00", "10:00"))).doesNotThrowAnyException();
    }

    @Test void reschedulingExcludesItsOwnSession() {
        existing(session(1L, "08:00", "09:00"));
        assertThatCode(() -> validator.assertAvailable(session(1L, "08:00", "09:00"))).doesNotThrowAnyException();
    }

    @Test void aPendingExtensionUsesBranchCapacityUntilItsEnd() {
        var booked = session(1L, "08:00", "08:45");
        existing(booked);
        when(addons.findActiveExtensionHolds(eq(1L), eq(booked.getSessionDate()), any()))
                .thenReturn(List.of(SessionPtAddon.builder().session(booked)
                        .slotStart(LocalTime.of(8, 45)).slotEnd(LocalTime.of(9, 30)).extraBlocks(1).build()));
        assertThatThrownBy(() -> validator.assertAvailable(session(null, "09:00", "09:45")))
                .isInstanceOf(BusinessException.class).hasMessageContaining("Branch capacity");
        assertThatCode(() -> validator.assertAvailable(session(null, "09:30", "10:15")))
                .doesNotThrowAnyException();
    }

    @Test void AllDayBookingConsumesCapacityAtEveryTime() {
        existing(session(1L, null, null));
        assertThatThrownBy(() -> validator.assertAvailable(session(null, "08:00", "09:00")))
                .isInstanceOf(BusinessException.class);
    }

    @Test void capacityPreviewUsesTheSharedOverlapRule() {
        var full = BranchCapacityValidator.fullIntervals(List.of(
                session(1L, "08:00", "09:00"), session(2L, "08:15", "09:30")), 2);
        assertThat(full).containsExactly(new BranchCapacityValidator.FullInterval(
                LocalTime.of(8, 15), LocalTime.of(9, 0)));
        assertThat(full.getFirst().overlaps(LocalTime.of(9, 0), LocalTime.of(10, 0))).isFalse();
    }
}
