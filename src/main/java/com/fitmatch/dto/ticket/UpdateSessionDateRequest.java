package com.fitmatch.dto.ticket;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalTime;

/** Dời ngày tập — chỉ vé DAY; vé nhiều ngày chỉ đổi giờ trong ngày (sheet 7). */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateSessionDateRequest {

    @NotNull(message = "date is required")
    private LocalDate date;
    private LocalTime slotStart;
    @Positive
    private Long ptId;
    @Positive
    private Long branchId;
}
