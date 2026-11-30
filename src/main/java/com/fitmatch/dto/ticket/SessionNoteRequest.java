package com.fitmatch.dto.ticket;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SessionNoteRequest(@NotNull @Size(max = 2000) @jakarta.validation.constraints.Pattern(regexp = "(?s)(?:|.*[^\\p{Z}\\s].*)") String note) {}
