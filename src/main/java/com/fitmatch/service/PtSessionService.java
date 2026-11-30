package com.fitmatch.service;

import com.fitmatch.dto.ticket.TrainingSessionResponse;

import java.time.LocalDate;
import java.util.List;

/** PT xem lịch dạy và xác nhận đã nhận lịch. */
public interface PtSessionService {

    List<TrainingSessionResponse> mySessions(String ptUsername, LocalDate from, LocalDate to);

    TrainingSessionResponse acknowledge(String ptUsername, Long sessionId);
}
