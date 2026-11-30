package com.fitmatch.dto.ticket;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;

public record GroupClassRequest(
        @NotBlank @Size(max = 150) String name,
        @NotNull @Positive Long branchId,
        @NotNull @Positive Long ptId,
        @NotNull LocalDate date,
        @NotNull LocalTime startTime,
        @Min(1) @Max(720) int durationMinutes,
        @NotNull @Digits(integer = 10, fraction = 0) @Positive BigDecimal price,
        @Min(2) @Max(1000) int capacity,
        @Size(max = 1000) String description,
        @Digits(integer = 10, fraction = 0) @PositiveOrZero BigDecimal ptPrice,
        @Min(1) @Max(1000) Integer minParticipants) {

    public BigDecimal trainerPrice() {
        return ptPrice == null ? BigDecimal.ZERO : ptPrice;
    }

    public int minimum() {
        return minParticipants == null ? 1 : minParticipants;
    }
}
