package com.fitmatch.service;

import com.fitmatch.common.enums.AttendanceStatus;
import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.common.enums.TicketStatus;
import com.fitmatch.dto.ticket.AttendanceRequest;
import com.fitmatch.dto.ticket.TrainingSessionResponse;
import com.fitmatch.entity.TrainingSession;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.repository.TrainingSessionRepository;
import com.fitmatch.service.support.GymProfileResolver;
import com.fitmatch.service.support.NotificationDispatcher;
import com.fitmatch.service.support.SessionLifecycle;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;

@Service
@RequiredArgsConstructor
public class SessionRecordService {
    private static final ZoneId GYM_TIME_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final SecureRandom RANDOM = new SecureRandom();
    private final TrainingSessionRepository sessions;
    private final SessionPtAddonService addonService;
    private final GymProfileResolver gyms;
    private final SessionLifecycle lifecycle;
    private final NotificationDispatcher notificationDispatcher;
    private final GroupClassService groupClasses;

    public record AttendanceQr(String code, OffsetDateTime expiresAt) {}

    @Transactional
    public AttendanceQr issueQr(String customer, Long id) {
        TrainingSession session = sessions.findByIdAndTicket_Customer_Username(id, customer)
                .orElseThrow(() -> new ResourceNotFoundException("Training session", id));
        addonService.lockForMutation(session);
        LocalDateTime now = LocalDateTime.now(GYM_TIME_ZONE);
        requireQrAttendance(session, now);
        byte[] secret = new byte[24];
        RANDOM.nextBytes(secret);
        String code = "FMATT:" + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        LocalDateTime expiresAt = now.plusMinutes(2);
        session.setAttendanceQrHash(qrHash(session, code));
        session.setAttendanceQrExpiresAt(expiresAt);
        return new AttendanceQr(code, expiresAt.atZone(GYM_TIME_ZONE).toOffsetDateTime());
    }

    @Transactional
    public TrainingSessionResponse confirmQr(String gym, Long id, String code) {
        TrainingSession session = loadProviderSession(gym, id, true);
        LocalDateTime now = LocalDateTime.now(GYM_TIME_ZONE);
        requireQrAttendance(session, now);
        if (session.getAttendanceQrHash() == null || session.getAttendanceQrExpiresAt() == null
                || !session.getAttendanceQrExpiresAt().isAfter(now)
                || !MessageDigest.isEqual(session.getAttendanceQrHash().getBytes(StandardCharsets.US_ASCII),
                        qrHash(session, code).getBytes(StandardCharsets.US_ASCII))) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Mã QR không hợp lệ cho buổi này hoặc đã hết hạn.");
        }
        session.setAttendanceQrHash(null);
        session.setAttendanceQrExpiresAt(null);
        markCheckIn(session, gym, now);
        return TrainingSessionResponse.of(session);
    }

    private void requireQrAttendance(TrainingSession session, LocalDateTime now) {
        requireCurrentSession(session, now);
        if (session.getCheckedInAt() != null || session.getAttendanceStatus() == AttendanceStatus.ABSENT
                || session.getTicket().getStatus() != TicketStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Buổi tập không còn đủ điều kiện điểm danh bằng QR.");
        }
    }

    private String qrHash(TrainingSession session, String code) {
        String scope = session.getId() + ":" + session.getGymBranch().getId() + ":" + session.getSessionDate()
                + ":" + session.getPtSlotStart() + ":" + code;
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(scope.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    @Transactional
    public TrainingSessionResponse checkIn(String username, Long id, boolean gymOperator) {
        TrainingSession session = loadProviderSession(username, id, gymOperator);
        if (session.getCheckedInAt() != null) {
            return TrainingSessionResponse.of(session);
        }
        LocalDateTime now = LocalDateTime.now(GYM_TIME_ZONE);
        requireCurrentPtSession(session, now);
        markCheckIn(session, username, now);
        return TrainingSessionResponse.of(session);
    }

    private void markCheckIn(TrainingSession session, String username, LocalDateTime now) {
        session.setCheckedInAt(now);
        session.setAttendanceStatus(AttendanceStatus.PRESENT);
        session.setAttendanceRecordedAt(now);
        session.setAttendanceRecordedBy(username);
        session.setAttendanceReason(null);
        lifecycle.recordNote(session, "Customer check-in recorded by " + username);
    }

    @Transactional
    public TrainingSessionResponse checkOut(String username, Long id, boolean gymOperator) {
        TrainingSession session = loadProviderSession(username, id, gymOperator);
        if (session.getCheckedOutAt() != null) {
            return TrainingSessionResponse.of(session);
        }
        LocalDateTime now = LocalDateTime.now(GYM_TIME_ZONE);
        if (gymOperator) requireCurrentSession(session, now);
        else requireCurrentPtSession(session, now);
        if (session.getCheckedInAt() == null || session.getCheckedInAt().isAfter(now)
                || session.getAttendanceStatus() == AttendanceStatus.ABSENT) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Học viên cần check-in trước khi check-out");
        }
        if (session.getPtSlotStart() != null && session.getPtSlotStart().isAfter(now.toLocalTime())) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Chưa đến giờ bắt đầu buổi tập");
        }
        session.setCheckedOutAt(now);
        session.setCheckedOutBy(username);
        lifecycle.recordNote(session, "Customer check-out confirmed by " + username);
        return TrainingSessionResponse.of(session);
    }

    private TrainingSession loadProviderSession(String username, Long id, boolean gymOperator) {
        if (gymOperator) {
            gyms.requireApprovedGym(username);
        }
        var owned = gymOperator ? sessions.findByIdAndTicket_GymProfile_User_Username(id, username)
                : sessions.findByIdAndPtProfile_User_Username(id, username);
        TrainingSession session = owned.orElseThrow(() -> new ResourceNotFoundException("Training session", id));
        addonService.lockForMutation(session);
        if (!gymOperator && (session.getPtProfile() == null
                || !username.equals(session.getPtProfile().getUser().getUsername()))) {
            throw new ResourceNotFoundException("Training session", id);
        }
        return session;
    }

    private void requireCurrentPtSession(TrainingSession session, LocalDateTime now) {
        requireCurrentSession(session, now);
        if (session.getPtProfile() == null) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Buổi tập chưa có PT.");
        }
    }

    private void requireCurrentSession(TrainingSession session, LocalDateTime now) {
        if (session.getGroupClass() != null) groupClasses.requireCanAttend(session.getGroupClass(), now);
        if (session.getStatus() != SessionStatus.SCHEDULED || !now.toLocalDate().equals(session.getSessionDate())) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Chỉ điểm danh trong ngày tập của buổi đã đặt.");
        }
    }

    @Transactional
    public TrainingSessionResponse attendance(String gym, Long id, AttendanceRequest request) {
        gyms.requireApprovedGym(gym);
        var session = sessions.findByIdAndTicket_GymProfile_User_Username(id, gym)
                .orElseThrow(() -> new ResourceNotFoundException("Training session", id));
        addonService.lockForMutation(session);
        LocalDateTime now = LocalDateTime.now(GYM_TIME_ZONE);
        if (session.getGroupClass() != null) groupClasses.requireCanAttend(session.getGroupClass(), now);
        if (session.getSessionDate().isAfter(now.toLocalDate())
                || session.getStatus() != SessionStatus.SCHEDULED && session.getStatus() != SessionStatus.DONE) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Attendance can only be recorded for a started session");
        }
        if (session.getSessionDate().equals(now.toLocalDate()) && session.getPtSlotStart() != null
                && (session.getPtSlotStart().isAfter(now.toLocalTime())
                || request.status() == AttendanceStatus.ABSENT && session.getPtSlotEnd() != null
                    && session.getPtSlotEnd().isAfter(now.toLocalTime()))) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "The session has not reached the attendance recording time");
        }
        if (request.status() == AttendanceStatus.UNRECORDED) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Choose PRESENT or ABSENT");
        }
        var previous = session.getAttendanceStatus();
        boolean changed = previous != request.status() || !gym.equals(session.getAttendanceRecordedBy());
        session.setAttendanceStatus(request.status());
        session.setAttendanceRecordedAt(now);
        session.setAttendanceRecordedBy(gym);
        session.setAttendanceReason(request.reason().trim());
        lifecycle.recordNote(session, "Attendance " + previous + " -> " + request.status()
                + " by " + gym + ": " + request.reason().trim());
        sessions.save(session);
        if (changed) {
            notificationDispatcher.sessionAttendanceRecorded(session, false);
        }
        return TrainingSessionResponse.of(session);
    }

    @Transactional
    public TrainingSessionResponse note(String username, Long id, String note) {
        var customer = sessions.findByIdAndTicket_Customer_Username(id, username);
        var session = customer.or(() -> sessions.findByIdAndPtProfile_User_Username(id, username))
                .orElseThrow(() -> new ResourceNotFoundException("Training session", id));
        addonService.lockForMutation(session);
        if (username.equals(session.getTicket().getCustomer().getUsername())) session.setCustomerNote(note.trim());
        else if (session.getPtProfile() != null && username.equals(session.getPtProfile().getUser().getUsername())) {
            session.setPtNote(note.trim());
        } else {
            throw new ResourceNotFoundException("Training session", id);
        }
        lifecycle.recordNote(session, "Session note updated by " + username);
        sessions.save(session);
        return TrainingSessionResponse.of(session);
    }
}
