package com.fitmatch.service.impl;

import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.dto.ticket.TrainingSessionResponse;
import com.fitmatch.repository.TrainingSessionRepository;
import com.fitmatch.service.PtSessionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

@Service
@RequiredArgsConstructor
public class PtSessionServiceImpl implements PtSessionService {

    private final TrainingSessionRepository sessionRepository;
    private final com.fitmatch.service.SessionPtAddonService addonService;
    private final com.fitmatch.service.support.SessionLifecycle sessionLifecycle;

    @Override
    @Transactional
    public TrainingSessionResponse acknowledge(String ptUsername, Long sessionId) {
        var session = sessionRepository.findByIdAndPtProfile_User_Username(sessionId, ptUsername)
                .orElseThrow(() -> new com.fitmatch.exception.ResourceNotFoundException("Training session", sessionId));
        addonService.lockForMutation(session);
        if (session.getStatus() != SessionStatus.SCHEDULED || session.getPtProfile() == null
                || !ptUsername.equals(session.getPtProfile().getUser().getUsername())) {
            throw new com.fitmatch.exception.BusinessException(com.fitmatch.common.enums.ErrorCode.INVALID_STATE,
                    "Buổi tập không còn chờ xác nhận lịch");
        }
        if (session.getPtAcknowledgedAt() == null) {
            session.setPtAcknowledgedAt(java.time.LocalDateTime.now());
            sessionLifecycle.recordNote(session, "PT xác nhận đã nhận lịch");
            sessionRepository.save(session);
        }
        return TrainingSessionResponse.forPt(session);
    }

    @Override
    @Transactional(readOnly = true)
    public List<TrainingSessionResponse> mySessions(String ptUsername, LocalDate from, LocalDate to) {
        return sessionRepository
                .findByPtProfile_User_UsernameAndSessionDateBetweenAndStatusInOrderBySessionDateAscPtSlotStartAsc(
                        ptUsername, from, to, List.of(SessionStatus.SCHEDULED, SessionStatus.DONE))
                .stream().map(TrainingSessionResponse::forPt).toList();
    }
}
