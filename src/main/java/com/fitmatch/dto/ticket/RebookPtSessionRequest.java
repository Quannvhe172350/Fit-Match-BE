package com.fitmatch.dto.ticket;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Getter;
import lombok.Setter;
import java.time.LocalDate;
import java.time.LocalTime;

@Getter
@Setter
public class RebookPtSessionRequest {
    @NotNull
    private LocalDate date;
    @NotNull
    @Positive
    private Long ptId;
    @NotNull
    private LocalTime slotStart;
}
