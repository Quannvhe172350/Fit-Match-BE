package com.fitmatch.service.impl;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.LeaveScope;
import com.fitmatch.common.enums.LeaveStatus;
import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.common.response.PageResponse;
import com.fitmatch.dto.gym.GymLeavePolicyDto;
import com.fitmatch.dto.pt.PtLeaveRequestCreate;
import com.fitmatch.dto.pt.PtLeaveRequestResponse;
import com.fitmatch.entity.GymProfile;
import com.fitmatch.entity.GymShift;
import com.fitmatch.entity.PtLeaveRequest;
import com.fitmatch.entity.PtProfile;
import com.fitmatch.entity.TrainingSession;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.repository.GymProfileRepository;
import com.fitmatch.repository.GymShiftRepository;
import com.fitmatch.repository.PtLeaveRequestRepository;
import com.fitmatch.repository.PtProfileRepository;
import com.fitmatch.repository.PtShiftAssignmentRepository;
import com.fitmatch.repository.TrainingSessionRepository;
import com.fitmatch.service.PtLeaveRequestService;
import com.fitmatch.service.SystemConfigService;
import com.fitmatch.service.support.NotificationDispatcher;
import com.fitmatch.service.support.SessionSchedulingValidator;
import com.fitmatch.service.support.ShiftSlotResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Đơn nghỉ của PT, có hiệu lực sau khi gym duyệt. */
@Slf4j
@Service
@RequiredArgsConstructor
public class PtLeaveRequestServiceImpl implements PtLeaveRequestService {

    /** Đơn còn hiệu lực — tiêu hạn mức và chặn đơn chồng lên. */
    private static final Set<LeaveStatus> EFFECTIVE =
            Set.of(LeaveStatus.PENDING, LeaveStatus.APPROVED);

    /** Trần khoảng ngày một đơn: nghỉ hơn một năm là nghỉ việc, không phải xin nghỉ. */
    private static final int MAX_LEAVE_DAYS = 366;

    private final PtLeaveRequestRepository leaveRepository;
    private final com.fitmatch.service.support.PrivateDocumentAccess privateDocuments;
    private final PtProfileRepository ptProfileRepository;
    private final GymProfileRepository gymProfileRepository;
    private final GymShiftRepository shiftRepository;
    private final PtShiftAssignmentRepository assignmentRepository;
    private final TrainingSessionRepository sessionRepository;
    private final jakarta.persistence.EntityManager entityManager;
    private final SystemConfigService systemConfigService;
    private final ShiftSlotResolver slotResolver;
    private final NotificationDispatcher notificationDispatcher;

    // ==================== Phía PT ====================

    @Override
    @Transactional(readOnly = true)
    public PageResponse<PtLeaveRequestResponse> myRequests(String ptUsername, Pageable pageable) {
        return PageResponse.of(
                leaveRepository.findByPtProfile_User_UsernameOrderByCreatedAtDesc(ptUsername, pageable),
                PtLeaveRequestResponse::of);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PtLeaveRequestResponse submit(String ptUsername, PtLeaveRequestCreate request) {
        privateDocuments.requireOwnedAttachment(ptUsername, request.getAttachmentUrl());
        PtProfile pt = requirePt(ptUsername);
        lockPt(pt.getId());
        GymProfile gym = pt.getGymProfile();
        if (gym == null) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "PT chưa thuộc phòng gym nào — không có ai duyệt đơn nghỉ");
        }

        List<String> reasons = new ArrayList<>();
        LocalDate from = request.getFromDate();
        LocalDate to = request.getToDate();
        if (to.isBefore(from)) {
            reasons.add("ngày kết thúc phải sau hoặc bằng ngày bắt đầu");
        } else if (ChronoUnit.DAYS.between(from, to) >= MAX_LEAVE_DAYS) {
            reasons.add("khoảng nghỉ tối đa " + MAX_LEAVE_DAYS + " ngày một đơn");
        }
        if (from.isBefore(LocalDate.now(SessionSchedulingValidator.SCHEDULING_ZONE))) {
            reasons.add("không thể xin nghỉ cho ngày đã qua");
        }

        Set<GymShift> shifts = reasons.isEmpty() ? resolveShifts(pt, request, reasons) : Set.of();
        if (request.getScope() == LeaveScope.TIME_RANGE) {
            if (request.getStartTime() == null || request.getEndTime() == null) {
                reasons.add("phạm vi theo khoảng giờ phải có giờ bắt đầu và giờ kết thúc");
            } else if (!request.getStartTime().isBefore(request.getEndTime())) {
                reasons.add("giờ kết thúc phải sau giờ bắt đầu");
            }
        }
        String reason = request.getReason() == null ? "" : request.getReason().strip();
        if (reason.isBlank()) {
            reasons.add("vui lòng nhập lý do");
        }
        if (!reasons.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "Đơn nghỉ không hợp lệ: " + String.join("; ", reasons));
        }

        assertNoOverlappingRequest(pt, from, to);
        assertWithinMonthlyQuota(pt, gym, from);

        PtLeaveRequest leave = PtLeaveRequest.builder()
                .ptProfile(pt)
                .gymProfile(gym)
                .type(request.getType())
                .scope(request.getScope())
                .fromDate(from)
                .toDate(to)
                .startTime(request.getScope() == LeaveScope.TIME_RANGE ? request.getStartTime() : null)
                .endTime(request.getScope() == LeaveScope.TIME_RANGE ? request.getEndTime() : null)
                .shifts(shifts)
                .reason(reason)
                .attachmentUrl(request.getAttachmentUrl())
                .status(LeaveStatus.PENDING)
                .build();

        PtLeaveRequest saved = leaveRepository.save(leave);
        notificationDispatcher.ptLeaveSubmitted(gym.getUser(), pt.getDisplayName(), saved);
        log.info("PT {} submitted leave {} [{}..{}] scope={} type={}",
                ptUsername, saved.getId(), from, to, saved.getScope(), saved.getType());
        return PtLeaveRequestResponse.of(saved);
    }

    @Override
    @Transactional
    public PtLeaveRequestResponse cancel(String ptUsername, Long requestId) {
        PtLeaveRequest leave = leaveRepository.findByIdAndPtProfile_User_Username(requestId, ptUsername)
                .orElseThrow(() -> new ResourceNotFoundException("Leave request", requestId));
        entityManager.refresh(leave, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (leave.getStatus() != LeaveStatus.PENDING) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "Chỉ huỷ được đơn đang chờ duyệt (hiện: " + leave.getStatus() + ")");
        }
        leave.setStatus(LeaveStatus.CANCELLED);
        leaveRepository.save(leave);
        log.info("PT {} cancelled leave {}", ptUsername, requestId);
        return PtLeaveRequestResponse.of(leave);
    }

    // ==================== Phía Gym ====================

    @Override
    @Transactional(readOnly = true)
    public PageResponse<PtLeaveRequestResponse> gymRequests(String gymUsername, LeaveStatus status,
                                                            Pageable pageable) {
        return PageResponse.of(status == null
                        ? leaveRepository.findByGymProfile_User_UsernameOrderByCreatedAtDesc(
                                gymUsername, pageable)
                        : leaveRepository.findByGymProfile_User_UsernameAndStatusOrderByCreatedAtDesc(
                                gymUsername, status, pageable),
                PtLeaveRequestResponse::of);
    }

    @Override
    @Transactional(readOnly = true)
    public long countPending(String gymUsername) {
        return leaveRepository.countByGymProfile_User_UsernameAndStatus(gymUsername, LeaveStatus.PENDING);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PtLeaveRequestResponse approve(String gymUsername, Long requestId) {
        PtLeaveRequest leave = requireOfGym(gymUsername, requestId);
        // Slot booking takes the same PT lock before validating availability.
        lockPt(leave.getPtProfile().getId());
        lockPending(leave);
        LocalDateTime now = LocalDateTime.now(SessionSchedulingValidator.SCHEDULING_ZONE);
        assertNoGroupClassConflict(leave, now);
        List<TrainingSession> affected = affectedSessions(leave, now);
        if (!affected.isEmpty()) {
            TrainingSession first = affected.getFirst();
            throw new BusinessException(ErrorCode.INVALID_STATE, "Khung giờ xin nghỉ trùng "
                    + affected.size() + " buổi PT đã đặt (ví dụ: " + first.getSessionDate()
                    + " " + first.getPtSlotStart() + "). Hãy xử lý các buổi trùng trước khi duyệt.");
        }

        leave.setStatus(LeaveStatus.APPROVED);
        leave.setReviewedBy(gymUsername);
        leave.setReviewedAt(now);
        leaveRepository.saveAndFlush(leave);

        notificationDispatcher.ptLeaveApproved(leave.getPtProfile().getUser(), leave, 0);
        log.info("Gym {} approved leave {}", gymUsername, requestId);
        return PtLeaveRequestResponse.of(leave);
    }

    @Override
    @Transactional
    public PtLeaveRequestResponse reject(String gymUsername, Long requestId, String reason) {
        PtLeaveRequest leave = requireOfGym(gymUsername, requestId);
        lockPending(leave);
        leave.setStatus(LeaveStatus.REJECTED);
        leave.setRejectReason(reason);
        leave.setReviewedBy(gymUsername);
        leave.setReviewedAt(LocalDateTime.now());
        leaveRepository.save(leave);

        notificationDispatcher.ptLeaveRejected(leave.getPtProfile().getUser(), leave, reason);
        log.info("Gym {} rejected leave {}", gymUsername, requestId);
        return PtLeaveRequestResponse.of(leave);
    }

    @Override
    @Transactional(readOnly = true)
    public GymLeavePolicyDto getPolicy(String gymUsername) {
        GymProfile gym = requireGym(gymUsername);
        return GymLeavePolicyDto.builder()
                .enabled(gym.isLeaveQuotaEnabled())
                .monthlyQuota(gym.getLeaveMonthlyQuota())
                .build();
    }

    @Override
    @Transactional
    public GymLeavePolicyDto updatePolicy(String gymUsername, GymLeavePolicyDto policy) {
        GymProfile gym = requireGym(gymUsername);
        boolean enabled = Boolean.TRUE.equals(policy.getEnabled());
        if (enabled && policy.getMonthlyQuota() == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "monthlyQuota is required when the quota is enabled");
        }
        gym.setLeaveQuotaEnabled(enabled);
        gym.setLeaveMonthlyQuota(enabled ? policy.getMonthlyQuota() : null);
        gymProfileRepository.save(gym);
        log.info("Gym {} set leave quota: enabled={}, quota={}",
                gymUsername, enabled, gym.getLeaveMonthlyQuota());
        return GymLeavePolicyDto.builder()
                .enabled(gym.isLeaveQuotaEnabled())
                .monthlyQuota(gym.getLeaveMonthlyQuota())
                .build();
    }

    // ==================== Ràng buộc ====================

    private void assertNoOverlappingRequest(PtProfile pt, LocalDate from, LocalDate to) {
        List<PtLeaveRequest> overlapping =
                leaveRepository.findOverlapping(pt.getId(), EFFECTIVE, from, to);
        if (!overlapping.isEmpty()) {
            String detail = overlapping.stream()
                    .map(r -> "#" + r.getId() + " (" + r.getFromDate() + " - " + r.getToDate()
                            + ", " + r.getStatus() + ")")
                    .reduce((a, b) -> a + ", " + b).orElse("");
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "Đã có đơn nghỉ chồng lấn khoảng ngày này: " + detail
                            + ". Huỷ đơn cũ trước khi gửi đơn mới.");
        }
    }

    /**
     * Quyết định §4.2. Đếm theo THÁNG của {@code fromDate}: một đơn vắt qua hai
     * tháng vẫn tính một lượt vào tháng bắt đầu — đếm cả hai tháng sẽ phạt PT
     * hai lần cho cùng một lần nghỉ.
     */
    private void assertWithinMonthlyQuota(PtProfile pt, GymProfile gym, LocalDate from) {
        if (!gym.isLeaveQuotaEnabled() || gym.getLeaveMonthlyQuota() == null) {
            return;
        }
        LocalDate monthStart = from.withDayOfMonth(1);
        LocalDate monthEnd = monthStart.plusMonths(1).minusDays(1);
        long used = leaveRepository.countInMonth(pt.getId(), EFFECTIVE, monthStart, monthEnd);
        if (used >= gym.getLeaveMonthlyQuota()) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "Đã dùng hết " + used + "/" + gym.getLeaveMonthlyQuota()
                            + " lượt nghỉ của tháng " + monthStart.getMonthValue() + "/"
                            + monthStart.getYear() + ". Liên hệ phòng gym nếu có việc đột xuất.");
        }
    }

    // ==================== Buổi bị ảnh hưởng ====================

    /**
     * Buổi SCHEDULED của PT nằm trong phạm vi đơn. Duyệt theo NGÀY rồi đối chiếu
     * từng ca vì {@code scope} có thể chỉ phủ một phần ngày.
     *
     * <p>Chỉ SCHEDULED: buổi DONE đã diễn ra và buổi CANCELLED đã đóng, không
     * được đụng tới (edge case §7.10).
     */
    private void assertNoGroupClassConflict(PtLeaveRequest leave, LocalDateTime now) {
        Long ptId = leave.getPtProfile().getId();
        var groups = sessionRepository.occupyingGroupClasses(List.of(ptId), leave.getFromDate(), leave.getToDate());
        for (var group : groups) {
            var date = group.getClassDate();
            if (!LocalDateTime.of(date, group.getEndTime()).isAfter(now)) continue;
            if (leaveConflicts(leave, date, group.getStartTime(), group.getEndTime(), group.getGymBranch())) {
                throw new BusinessException(ErrorCode.INVALID_STATE,
                        "Khung giờ xin nghỉ đang có lớp nhóm. Hãy xử lý lớp trước khi duyệt.");
            }
        }
    }

    private List<TrainingSession> affectedSessions(PtLeaveRequest leave, LocalDateTime now) {
        Long ptId = leave.getPtProfile().getId();
        LocalDate from = leave.getFromDate().isBefore(now.toLocalDate())
                ? now.toLocalDate() : leave.getFromDate();
        List<TrainingSession> affected = new ArrayList<>();

        for (LocalDate date = from; !date.isAfter(leave.getToDate()); date = date.plusDays(1)) {
            List<TrainingSession> sessions = sessionRepository
                    .findByPtProfile_IdAndSessionDateAndStatusIn(
                            ptId, date, List.of(SessionStatus.SCHEDULED));
            for (TrainingSession session : sessions) {
                if (session.getGroupClass() != null || session.getCheckedOutAt() != null
                        || session.getPtSlotStart() == null) {
                    continue;
                }
                var end = session.getPtSlotEnd() == null
                        ? session.getPtSlotStart().plusMinutes(1) : session.getPtSlotEnd();
                if (!LocalDateTime.of(date, end).isAfter(now)) continue;
                if (leaveConflicts(leave, date, session.getPtSlotStart(), end, session.getGymBranch())) {
                    affected.add(session);
                }
            }
        }
        return affected;
    }

    private boolean leaveConflicts(PtLeaveRequest leave, LocalDate date,
                                   LocalTime start, LocalTime end, com.fitmatch.entity.GymBranch branch) {
        if (leave.getScope() == LeaveScope.SHIFT) {
            return branch != null && leave.getShifts().stream()
                    .anyMatch(shift -> shift.getGymBranch().getId().equals(branch.getId())
                            && slotResolver.overlaps(start, end, shift.getStartTime(), shift.getEndTime()));
        }
        return slotResolver.leaveCovers(leave, date, start, end, null);
    }

    // ==================== helpers ====================

    private Set<GymShift> resolveShifts(PtProfile pt, PtLeaveRequestCreate request,
                                        List<String> reasons) {
        if (request.getScope() != LeaveScope.SHIFT) {
            return new LinkedHashSet<>();
        }
        if (request.getShiftIds() == null || request.getShiftIds().isEmpty()) {
            reasons.add("phạm vi theo ca phải chọn ít nhất một ca");
            return new LinkedHashSet<>();
        }
        var roster = assignmentRepository.findActiveByPtBetween(
                pt.getId(), request.getFromDate(), request.getToDate());
        Set<Long> rosterShiftIds = new LinkedHashSet<>();
        roster.forEach(assignment -> rosterShiftIds.add(assignment.getGymShift().getId()));
        Map<Long, GymShift> availableShifts = new HashMap<>();
        for (GymShift shift : shiftRepository.findActiveShiftsOfPtBranches(pt.getId())) {
            if (rosterShiftIds.contains(shift.getId())) {
                availableShifts.put(shift.getId(), shift);
            }
        }
        Set<GymShift> shifts = new LinkedHashSet<>();
        for (Long shiftId : request.getShiftIds()) {
            GymShift shift = availableShifts.get(shiftId);
            if (shift == null) {
                reasons.add("ca #" + shiftId + " không có trong lịch được xếp trong khoảng ngày đã chọn");
            } else {
                shifts.add(shift);
            }
        }
        return shifts;
    }

    private PtLeaveRequest requireOfGym(String gymUsername, Long requestId) {
        return leaveRepository
                .findByIdAndGymProfile_User_Username(requestId, gymUsername)
                .orElseThrow(() -> new ResourceNotFoundException("Leave request", requestId));
    }

    private void lockPt(Long ptId) {
        ptProfileRepository.lockById(ptId)
                .orElseThrow(() -> new ResourceNotFoundException("PT profile", ptId));
    }

    private void lockPending(PtLeaveRequest leave) {
        entityManager.refresh(leave, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (leave.getStatus() != LeaveStatus.PENDING) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "Đơn không còn ở trạng thái chờ duyệt (hiện: " + leave.getStatus() + ")");
        }
    }

    private PtProfile requirePt(String username) {
        return ptProfileRepository.findByUser_Username(username)
                .orElseThrow(() -> new ResourceNotFoundException("PT profile for user", username));
    }

    private GymProfile requireGym(String username) {
        return gymProfileRepository.findByUser_Username(username)
                .orElseThrow(() -> new ResourceNotFoundException("Gym profile for user", username));
    }
}
