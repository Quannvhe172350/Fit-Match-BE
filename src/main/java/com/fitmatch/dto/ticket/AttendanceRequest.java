package com.fitmatch.dto.ticket;

import com.fitmatch.common.enums.AttendanceStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record AttendanceRequest(@NotNull AttendanceStatus status, @NotBlank @Size(max = 500) String reason) {}
