package com.fitmatch.dto.ticket;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;
import java.time.LocalDate;
import java.time.LocalTime;

@Getter
@Setter
public class PtSessionCancellationRequest {
    @NotBlank
    @Size(max = 1000)
    private String reason;
    private LocalDate proposedDate;
    private LocalTime proposedSlotStart;
}
