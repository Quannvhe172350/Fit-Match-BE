package com.fitmatch.service.impl;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.common.enums.SettlementStatus;
import com.fitmatch.common.enums.TicketKind;
import com.fitmatch.common.enums.TicketStatus;
import com.fitmatch.dto.pt.PtSlotCellDto;
import com.fitmatch.dto.ticket.ScheduleTicketRequest;
import com.fitmatch.dto.ticket.TicketResponse;
import com.fitmatch.dto.ticket.TrainingSessionResponse;
import com.fitmatch.dto.ticket.UpdateSessionPtRequest;
import com.fitmatch.entity.GroupClass;
import com.fitmatch.entity.GymBranch;
import com.fitmatch.entity.PtProfile;
import com.fitmatch.entity.Ticket;
import com.fitmatch.entity.TrainingSession;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.repository.GymBranchRepository;
import com.fitmatch.repository.PtProfileRepository;
import com.fitmatch.repository.TicketRepository;
import com.fitmatch.repository.TicketTypeRepository;
import com.fitmatch.repository.TrainingSessionRepository;
import com.fitmatch.service.SessionPtCancellationService;
import com.fitmatch.service.PtSlotQueryService;
import com.fitmatch.service.TicketSchedulingService;
import com.fitmatch.service.SettlementService;
import com.fitmatch.service.support.NotificationDispatcher;
import com.fitmatch.service.support.PackageDayGenerator;
import com.fitmatch.service.support.PtSlotValidator;
import com.fitmatch.service.support.SessionLifecycle;
import com.fitmatch.service.support.SessionSchedulingValidator;
import com.fitmatch.service.support.TicketLifecycle;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class TicketSchedulingServiceImpl implements TicketSchedulingService {

    private final TicketRepository ticketRepository;
    private final TrainingSessionRepository sessionRepository;
    private final PtProfileRepository ptProfileRepository;
    private final SessionSchedulingValidator schedulingValidator;
    private final PtSlotValidator ptSlotValidator;
    private final PackageDayGenerator packageDayGenerator;
    private final SessionLifecycle sessionLifecycle;
    private final NotificationDispatcher notificationDispatcher;
    private final SessionPtCancellationService ptCancellationService;
    private final com.fitmatch.service.support.SessionCancelRefundCalculator cancelRefundCalculator;
    private final com.fitmatch.service.WalletService walletService;
    private final com.fitmatch.service.SessionPtAddonService addonService;
    private final com.fitmatch.service.support.BranchCapacityValidator capacityValidator;
    private final PtSlotQueryService slotQueryService;
    private final TicketTypeRepository ticketTypeRepository;
    private final GymBranchRepository branchRepository;
    private final com.fitmatch.service.GroupClassService groupClasses;
    private final com.fitmatch.service.LoyaltyService loyaltyService;
    private final TicketLifecycle ticketLifecycle;
    private final SettlementService settlementService;

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TicketResponse schedule(String customerUsername, Long ticketId, ScheduleTicketRequest request) {
        Ticket ticket = ticketRepository.lockOwned(ticketId, customerUsername)
                .orElseThrow(() -> new ResourceNotFoundException("Ticket", ticketId));
        if (ticket.getGroupClass() != null) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Vé lớp nhóm đã có buổi tập cố định");
        }
        ticketTypeRepository.lockForScheduling(ticket.getTicketType().getId());
        List<LocalDate> dates = resolveDates(ticket, request);
        schedulingValidator.assertSchedulable(ticket, dates);

        Map<Integer, ScheduleTicketRequest.DayPt> ptByDay = ptByDayIndex(ticket, request);

        // day_index tiếp tục từ những ngày đã đặt trước đó (vé DAY chỉ có 1 ngày,
        // nhưng vé gói huỷ dở rồi đặt lại vẫn phải tránh đụng unique key).
        int nextIndex = sessionRepository.maxDayIndex(ticketId) + 1;

        ptByDay.values().stream().map(ScheduleTicketRequest.DayPt::getPtId)
                .filter(java.util.Objects::nonNull).distinct().sorted().forEach(this::lockPt);

        List<TrainingSession> created = new ArrayList<>();
        for (int i = 0; i < dates.size(); i++) {
            LocalDate date = dates.get(i);
            int dayIndex = nextIndex + i;
            ScheduleTicketRequest.DayPt pt = ptByDay.get(i + 1);

            TrainingSession session = TrainingSession.builder()
                    .ticket(ticket)
                    .gymBranch(ticket.getGymBranch())
                    .dayIndex(dayIndex)
                    .sessionDate(date)
                    .status(SessionStatus.SCHEDULED)
                    .build();
            if (pt != null && pt.getPtId() != null) {
                applyPt(ticket, session, pt.getPtId(), pt.getSlotStart(), date);
            }
            capacityValidator.assertAvailable(session);
            created.add(sessionRepository.save(session));
        }

        // startDate là mốc tính hoàn tiền một phần (câu 11) — luôn là ngày sớm nhất.
        LocalDate earliest = dates.stream().min(LocalDate::compareTo).orElseThrow();
        if (ticket.getStartDate() == null || earliest.isBefore(ticket.getStartDate())) {
            ticket.setStartDate(earliest);
        }
        ticketRepository.save(ticket);

        created.forEach(notificationDispatcher::sessionBooked);
        log.info("Customer {} scheduled {} day(s) for ticket {}", customerUsername, created.size(), ticketId);
        return TicketResponse.withSessions(ticket,
                sessionRepository.findByTicket_IdOrderByDayIndexAsc(ticketId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<TrainingSessionResponse> mySessions(String customerUsername, LocalDate from, LocalDate to) {
        // Buổi khách TỰ HUỶ vẫn hiện: ngày đó đã tiêu một ngày của vé (khách đã
        // nhận tiền hoàn), nên nếu giấu đi thì thẻ vé báo "đã xếp 3/10" mà lịch
        // chỉ có 2 buổi — người xem không có cách nào truy ra ngày thứ ba đi đâu.
        // CANCELLED (huỷ kéo theo khi hoàn cả vé) thì vẫn ẩn: vé đó đã chết.
        return sessionRepository
                .findByTicket_Customer_UsernameAndSessionDateBetweenAndStatusInOrderBySessionDateAsc(
                        customerUsername, from, to,
                        List.of(SessionStatus.SCHEDULED, SessionStatus.DONE,
                                SessionStatus.CANCELLED_BY_CUSTOMER, SessionStatus.CANCELLED_BY_GYM))
                .stream().map(TrainingSessionResponse::of).toList();
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TrainingSessionResponse updateDate(String customerUsername, Long sessionId, LocalDate date,
                                              LocalTime slotStart, Long ptId, Long branchId) {
        TrainingSession session = requireOwnedSession(customerUsername, sessionId);
        addonService.lockForMutation(session);
        Ticket ticket = session.getTicket();
        GymBranch targetBranch = rescheduleBranch(session, branchId);
        boolean branchChanged = !targetBranch.getId().equals(session.getGymBranch().getId());
        LocalDateTime now = LocalDateTime.now(SessionSchedulingValidator.SCHEDULING_ZONE);
        schedulingValidator.assertReschedulable(ticket, session, date, now, targetBranch);

        LocalDate oldDate = session.getSessionDate();
        LocalTime oldStart = session.getPtSlotStart();
        PtProfile originalTrainer = session.getPtProfile();
        Long originalTrainerId = originalTrainer == null ? null : originalTrainer.getId();
        boolean trainerChanged = ptId != null && !ptId.equals(originalTrainerId);
        if (originalTrainer == null && (slotStart != null || ptId != null)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Buổi tự tập chỉ đổi được ngày hoặc chi nhánh");
        }
        if (!branchChanged && !trainerChanged && oldDate.equals(date) && (slotStart == null || slotStart.equals(oldStart))) {
            return TrainingSessionResponse.of(session);
        }
        String oldBranchName = session.getGymBranch().getName();
        session.setGymBranch(targetBranch);
        if (originalTrainer != null) {
            LocalTime targetStart = slotStart != null || trainerChanged ? slotStart : oldStart;
            if (targetStart == null) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Chọn giờ tập với PT");
            }
            if (!LocalDateTime.of(date, targetStart).isAfter(now)) {
                throw new BusinessException(ErrorCode.INVALID_STATE, "Chọn khung giờ chưa bắt đầu");
            }
            applyPt(ticket, session, ptId == null ? originalTrainerId : ptId, targetStart, date);
        }
        session.setSessionDate(date);
        capacityValidator.assertAvailable(session);
        addonService.cancelPending(session);
        if (ticket.getKind() == TicketKind.DAY
                || (ticket.getStartDate() != null && date.isBefore(ticket.getStartDate()))) {
            ticket.setStartDate(date);
        }
        String from = oldStart == null ? oldDate.toString() : oldDate + " " + oldStart;
        String to = session.getPtSlotStart() == null ? date.toString() : date + " " + session.getPtSlotStart();
        String trainerChange = trainerChanged ? " (PT #" + originalTrainerId + " -> #" + ptId + ")" : "";
        String branchChange = branchChanged ? " (" + oldBranchName + " → " + targetBranch.getName() + ")" : "";
        sessionLifecycle.recordNote(session, "Dời lịch " + from + " -> " + to + trainerChange + branchChange);
        sessionRepository.save(session);

        notificationDispatcher.sessionRescheduled(session, oldDate);
        if (trainerChanged) {
            notificationDispatcher.sessionPtReleased(session.getId(), originalTrainer.getUser(), oldDate, oldStart);
        }
        return TrainingSessionResponse.of(session);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PtSlotCellDto> rescheduleSlots(String customerUsername, Long sessionId, LocalDate date,
                                              boolean includeAlternatives, Long branchId) {
        TrainingSession session = requireOwnedSession(customerUsername, sessionId);
        GymBranch targetBranch = rescheduleBranch(session, branchId);
        LocalDateTime now = LocalDateTime.now(SessionSchedulingValidator.SCHEDULING_ZONE);
        schedulingValidator.assertReschedulable(session.getTicket(), session, date, now, targetBranch);
        if (session.getPtProfile() == null) return List.of();
        Long requestedTrainer = includeAlternatives ? null : session.getPtProfile().getId();
        return slotQueryService.gridForReschedule(targetBranch.getId(), requestedTrainer,
                date, session.requiredPtMinutes(), sessionId).stream()
                .filter(cell -> !cell.isTaken() && LocalDateTime.of(date, cell.getStartTime()).isAfter(now))
                .filter(cell -> !session.getTicket().isSingleSlotRequired()
                        || cell.getFirstSlotMinutes() == session.getTicket().getMinutesPerDay())
                .toList();
    }

    private GymBranch rescheduleBranch(TrainingSession session, Long branchId) {
        if (session.getGroupClass() != null) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Chọn một buổi lớp nhóm tương đương");
        }
        GymBranch current = session.getGymBranch();
        if (branchId == null || branchId.equals(current.getId())) {
            return current;
        }
        Long gymId = current.getGymProfile().getId();
        return branchRepository.findById(branchId)
                .filter(branch -> branch.isActive() && gymId.equals(branch.getGymProfile().getId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_ERROR,
                        "Chọn chi nhánh đang hoạt động trong cùng phòng gym"));
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TrainingSessionResponse setPt(String customerUsername, Long sessionId,
                                         UpdateSessionPtRequest request) {
        TrainingSession session = requireOwnedSession(customerUsername, sessionId);
        addonService.lockForMutation(session);
        Ticket ticket = session.getTicket();
        assertEditableSession(session);
        LocalDateTime now = LocalDateTime.now(SessionSchedulingValidator.SCHEDULING_ZONE);
        if (session.getPtSlotStart() == null && !session.getSessionDate().isAfter(now.toLocalDate())) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Đã quá hạn chỉnh sửa");
        }
        if (session.getPtSlotStart() != null && SessionSchedulingValidator.hasMissedRescheduleDeadline(session, now)) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Cần dời lịch trước giờ bắt đầu buổi tập ít nhất 12 giờ");
        }
        if (!LocalDateTime.of(session.getSessionDate(), request.getSlotStart()).isAfter(now)) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Chọn khung giờ chưa bắt đầu");
        }

        addonService.cancelPending(session);
        applyPt(ticket, session, request.getPtId(), request.getSlotStart(), session.getSessionDate());
        capacityValidator.assertAvailable(session);
        sessionLifecycle.recordNote(session, "Chọn PT #" + request.getPtId()
                + " khung " + request.getSlotStart());
        sessionRepository.save(session);
        // Quyết định §4.1: nếu buổi này đang chờ khách xử lý vì PT cũ xin nghỉ thì
        // việc chọn được PT mới CHÍNH LÀ câu trả lời — đóng luôn, không bắt khách
        // vào thêm một màn hình nữa để xác nhận.
        ptCancellationService.markReplaced(session.getId());

        notificationDispatcher.sessionPtAssigned(session);
        return TrainingSessionResponse.of(session);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TrainingSessionResponse rebookPt(String customerUsername, Long sessionId,
            com.fitmatch.dto.ticket.RebookPtSessionRequest request) {
        TrainingSession session = requireOwnedSession(customerUsername, sessionId);
        addonService.lockForMutation(session);
        Ticket ticket = session.getTicket();
        LocalDateTime now = LocalDateTime.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh"));
        if (session.getStatus() != SessionStatus.PT_REBOOK_AVAILABLE
                || ticket.getStatus() != com.fitmatch.common.enums.TicketStatus.ACTIVE
                || (ticket.getExpiresAt() != null && ticket.getExpiresAt().isBefore(now))
                || (ticket.getSettlementStatus() != com.fitmatch.common.enums.SettlementStatus.HELD
                    && ticket.getSettlementStatus() != com.fitmatch.common.enums.SettlementStatus.NONE)) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Lượt PT không còn đặt bù được hoặc vé cần được gia hạn");
        }
        if (!LocalDateTime.of(request.getDate(), request.getSlotStart()).isAfter(now)
                || (ticket.getExpiresAt() != null && request.getDate().isAfter(ticket.getExpiresAt().toLocalDate()))) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Chọn ca tương lai trong hạn dùng vé");
        }
        if (sessionRepository.existsByTicket_IdAndSessionDateAndStatusInAndIdNot(ticket.getId(),
                request.getDate(), SessionSchedulingValidator.CONSUMING_STATUSES, sessionId)) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Vé đã có buổi tập vào ngày này");
        }
        ticketTypeRepository.lockForScheduling(ticket.getTicketType().getId());
        applyPt(ticket, session, request.getPtId(), request.getSlotStart(), request.getDate());
        session.setSessionDate(request.getDate());
        capacityValidator.assertAvailable(session);
        clearSessionRecords(session);
        sessionLifecycle.transition(session, SessionStatus.SCHEDULED, "Khách đặt bù lượt PT bị hủy");
        addonService.cancelPending(session);
        sessionRepository.save(session);
        ptCancellationService.markReplaced(sessionId);
        notificationDispatcher.sessionBooked(session);
        return TrainingSessionResponse.of(session);
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TrainingSessionResponse rebookGymCancellation(String customerUsername, Long sessionId, LocalDate date,
                                                         Long ptId, LocalTime slotStart) {
        TrainingSession session = requireOwnedSession(customerUsername, sessionId);
        addonService.lockForMutation(session);
        Ticket ticket = session.getTicket();
        LocalDateTime now = LocalDateTime.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh"));
        if (session.getStatus() != SessionStatus.CANCELLED_BY_GYM
                || (ticket.getSettlementStatus() != com.fitmatch.common.enums.SettlementStatus.HELD
                    && ticket.getSettlementStatus() != com.fitmatch.common.enums.SettlementStatus.NONE)) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Buổi tập không còn lượt đặt bù do gym hủy.");
        }
        schedulingValidator.assertReplacementDate(ticket, date, now);
        if (sessionRepository.existsByTicket_IdAndSessionDateAndStatusInAndIdNot(ticket.getId(), date,
                SessionSchedulingValidator.CONSUMING_STATUSES, sessionId)) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Vé đã có buổi tập vào ngày này");
        }
        if ((ptId == null) != (slotStart == null)
                || (slotStart != null && !LocalDateTime.of(date, slotStart).isAfter(now))) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Chọn PT và khung giờ bắt đầu còn trống.");
        }
        ticketTypeRepository.lockForScheduling(ticket.getTicketType().getId());
        if (ptId != null) {
            applyPt(ticket, session, ptId, slotStart, date);
        } else {
            session.setPtProfile(null);
            session.setPtSlotStart(null);
            session.setPtSlotEnd(null);
        }
        session.setSessionDate(date);
        capacityValidator.assertAvailable(session);
        clearSessionRecords(session);
        session.setCancelRefundAmount(null);
        sessionLifecycle.transition(session, SessionStatus.SCHEDULED, "Khách đặt bù buổi do gym hủy");
        sessionRepository.save(session);
        notificationDispatcher.sessionBooked(session);
        return TrainingSessionResponse.of(session);
    }

    private static void clearSessionRecords(TrainingSession session) {
        session.setPtAcknowledgedAt(null);
        session.setGymAcknowledgedAt(null);
        session.setCheckedInAt(null);
        session.setCheckedOutAt(null);
        session.setCheckedOutBy(null);
        session.setAttendanceStatus(com.fitmatch.common.enums.AttendanceStatus.UNRECORDED);
        session.setAttendanceRecordedAt(null);
        session.setAttendanceRecordedBy(null);
        session.setAttendanceReason(null);
        session.setPtConfirmedAt(null);
        session.setPtAttendanceStatus(com.fitmatch.common.enums.AttendanceStatus.UNRECORDED);
        session.setPtConfirmedBy(null);
        session.setEvidenceUrl(null);
    }

    @Override
    @Transactional
    public TrainingSessionResponse removePt(String customerUsername, Long sessionId) {
        TrainingSession session = requireOwnedSession(customerUsername, sessionId);
        addonService.lockForMutation(session);
        assertEditableSession(session);
        if (!session.getSessionDate().isAfter(LocalDate.now(SessionSchedulingValidator.SCHEDULING_ZONE))) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Chỉ bỏ PT trước ngày tập");
        }
        if (session.getPtProfile() == null) {
            return TrainingSessionResponse.of(session);
        }
        if (session.getPaidPtDurationMinutes() != null) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "Buổi tập đã mua thêm giờ PT. Hãy đổi ca hoặc hủy buổi để xử lý khoản thanh toán.");
        }
        addonService.cancelPending(session);
        // Không hoàn tiền: phụ phí PT được tính theo VÉ (mọi ngày) chứ không theo
        // từng buổi, nên bỏ PT một ngày không sinh khoản phải trả lại.
        Long removedPtId = session.getPtProfile().getId();
        session.setPtProfile(null);
        session.setPtSlotStart(null);
        session.setPtSlotEnd(null);
        capacityValidator.assertAvailable(session);
        sessionLifecycle.recordNote(session, "Bỏ PT #" + removedPtId + " khỏi buổi tập");
        sessionRepository.save(session);
        return TrainingSessionResponse.of(session);
    }

    @Override
    @Transactional
    public TrainingSessionResponse checkIn(String customerUsername, Long sessionId) {
        TrainingSession session = requireOwnedSession(customerUsername, sessionId);
        addonService.lockForMutation(session);
        // Check-in chỉ có nghĩa với buổi có PT: buổi tự tập là vé cả ngày, khách
        // vào lúc nào cũng được và không ai cần ghi nhận.
        if (session.getPtProfile() == null) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "Chỉ check-in được cho buổi tập có PT");
        }
        if (session.getStatus() != SessionStatus.SCHEDULED) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "Buổi tập không còn ở trạng thái đặt trước (hiện: " + session.getStatus() + ")");
        }
        LocalDateTime now = LocalDateTime.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh"));
        if (!session.getSessionDate().equals(now.toLocalDate())) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "Chỉ check-in được trong ngày tập (" + session.getSessionDate() + ")");
        }
        if (session.getGroupClass() != null) groupClasses.requireCanAttend(session.getGroupClass(), now);
        if (session.getCheckedInAt() != null) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Buổi tập đã được check-in");
        }
        session.setCheckedInAt(now);
        if (session.getAttendanceStatus() == com.fitmatch.common.enums.AttendanceStatus.UNRECORDED) {
            session.setAttendanceStatus(com.fitmatch.common.enums.AttendanceStatus.PRESENT);
            session.setAttendanceRecordedAt(session.getCheckedInAt());
            session.setAttendanceRecordedBy(customerUsername);
            session.setAttendanceReason("Customer check-in");
        }
        // Buổi vẫn tiêu theo ngày (câu 9) — check-in KHÔNG đổi trạng thái.
        sessionLifecycle.recordNote(session, "Khách check-in");
        sessionRepository.save(session);
        return TrainingSessionResponse.of(session);
    }

    // ---------- helpers ----------

    private List<LocalDate> resolveDates(Ticket ticket, ScheduleTicketRequest request) {
        if (ticket.getKind() == TicketKind.DAY) {
            if (request.getDate() == null) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "date is required for a DAY ticket");
            }
            return List.of(request.getDate());
        }
        if (request.getStartDate() == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "startDate is required for a PACKAGE ticket");
        }
        return packageDayGenerator.generate(request.getStartDate(), ticket.getDayCount());
    }

    /** Gộp PT của vé DAY (trường phẳng) và vé PACKAGE (danh sách) về cùng một map. */
    private Map<Integer, ScheduleTicketRequest.DayPt> ptByDayIndex(Ticket ticket,
                                                                  ScheduleTicketRequest request) {
        Map<Integer, ScheduleTicketRequest.DayPt> map = new HashMap<>();
        if (ticket.getKind() == TicketKind.DAY) {
            if (request.getPtId() != null) {
                map.put(1, ScheduleTicketRequest.DayPt.builder()
                        .dayIndex(1).ptId(request.getPtId()).slotStart(request.getSlotStart()).build());
            }
            return map;
        }
        if (request.getDays() != null) {
            for (ScheduleTicketRequest.DayPt day : request.getDays()) {
                if (day.getDayIndex() == null) {
                    throw new BusinessException(ErrorCode.VALIDATION_ERROR, "dayIndex is required");
                }
                map.put(day.getDayIndex(), day);
            }
        }
        return map;
    }

    /** Gán PT + khung giờ vào một buổi, sau khi qua đủ năm điều kiện của PtSlotValidator. */
    private void applyPt(Ticket ticket, TrainingSession session, Long ptId,
                         LocalTime slotStart, LocalDate date) {
        if (!ticket.isWithPt() && !session.isPtAddonPaid()) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "Vé này không kèm PT — mua vé có PT để chọn huấn luyện viên");
        }
        if (slotStart == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "slotStart is required when a PT is selected");
        }
        if (!LocalDateTime.of(date, slotStart).isAfter(LocalDateTime.now(SessionSchedulingValidator.SCHEDULING_ZONE))) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Chọn khung giờ chưa bắt đầu");
        }
        /*
         * KHOÁ hồ sơ PT trước khi kiểm chỗ trống, và giữ tới hết transaction.
         *
         * <p>Trước đây chốt chặn cuối cùng là unique index (pt, ngày, giờ bắt đầu)
         * ở tầng CSDL (V91): hai request đồng thời cùng đọc "chưa ai đặt" rồi
         * cùng ghi thì một cái vỡ index. Từ khi buổi có thể DÀI HƠN MỘT SLOT,
         * index đó không còn đủ — hai buổi 08:00–10:00 và 09:00–10:00 đè nhau
         * nhưng khác giờ bắt đầu nên index cho qua cả hai.
         *
         * Kiểm giao khoảng ở tầng ứng dụng chỉ đúng khi hai request không chạy
         * song song, nên phải tuần tự hoá chúng: khoá này biến "đọc rồi ghi"
         * thành một thao tác nguyên tử trên từng PT. Khoá theo PT chứ không theo
         * bảng — hai khách đặt hai PT khác nhau vẫn chạy song song bình thường.
         */
        lockPt(ptId);

        PtSlotValidator.ResolvedSlot slot = ptSlotValidator.resolveSlot(
                ptId, session.getGymBranch().getId(), date, slotStart, session.getId(),
                session.requiredPtMinutes());
        if (ticket.isSingleSlotRequired() && java.time.Duration.between(slot.startTime(),
                slot.slots().getFirst().end()).toMinutes() != ticket.getMinutesPerDay()) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Chọn một khung giờ có thời lượng đúng bằng một buổi trên vé.");
        }
        PtProfile pt = session.getPtProfile();
        if (pt == null || !ptId.equals(pt.getId())) {
            pt = ptProfileRepository.findById(ptId)
                    .orElseThrow(() -> new ResourceNotFoundException("PT profile", ptId));
        }

        session.setAttendanceQrHash(null);
        session.setAttendanceQrExpiresAt(null);
        session.setPtProfile(pt);
        session.setPtAcknowledgedAt(null);
        session.setGymAcknowledgedAt(null);
        session.setPtSlotStart(slot.startTime());
        // Giờ kết thúc do CHUỖI CA quyết — khách chỉ chọn giờ bắt đầu, còn buổi
        // dài bao nhiêu thì vé nói (minutesPerDay) và chuỗi slot phải khớp đủ.
        session.setPtSlotEnd(slot.endTime());
        if (slot.spansMultipleShifts()) {
            log.info("Session {} spans {} shifts: {}–{}", session.getId(),
                    slot.slots().stream().map(sl -> sl.shift().getId()).distinct().count(),
                    slot.startTime(), slot.endTime());
        }
    }

    /** Buổi chỉ sửa được khi còn SCHEDULED và ngày tập chưa tới (mốc 00:00). */
    @Override
    @Transactional(readOnly = true)
    public com.fitmatch.dto.ticket.SessionCancellationQuote cancelQuote(String customerUsername,
                                                                        Long sessionId) {
        TrainingSession session = requireOwnedSession(customerUsername, sessionId);
        return quoteOf(session, cancelBlocker(session));
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public com.fitmatch.dto.ticket.SessionCancellationQuote cancel(String customerUsername,
                                                                    Long sessionId, String reason) {
        TrainingSession session = requireOwnedSession(customerUsername, sessionId);
        Long groupId = session.getGroupClass() == null ? null : session.getGroupClass().getId();
        if (groupId != null) {
            // Same lock order as class cancellation, payment and seat transfers.
            groupClasses.lockForSeatCancellation(groupId);
        }
        addonService.lockForMutation(session);
        if (groupId != null && (session.getGroupClass() == null || !groupId.equals(session.getGroupClass().getId()))) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Lịch lớp đã thay đổi, vui lòng tải lại.");
        }
        String blocker = cancelBlocker(session);
        if (blocker != null) {
            throw new BusinessException(ErrorCode.INVALID_STATE, blocker);
        }

        Ticket ticket = session.getTicket();
        var quote = cancelRefundCalculator.quote(session);
        BigDecimal refund = quote.amount();
        BigDecimal addonRefund = nvl(addonService.refundSession(session, quote.percent()));

        /*
         * Ghi sổ TRƯỚC khi chuyển tiền, cùng thứ tự với SessionPtCancellationServiceImpl:
         * đây là con số mà PartialRefundCalculator trừ đi khi hoàn cả vé về sau, và
         * là chốt chặn duy nhất giữ cho tổng hoàn không vượt số khách đã trả —
         * WalletService không bắt được vì nó kiểm held_balance TỔNG của gym.
         *
         * Tiền chỉ rút ra được khi vé còn ở HELD. Vé đã rời HELD (đã quyết toán
         * cho gym) thì không còn gì để hoàn: chặn ở cancelBlocker chứ không để
         * WalletService ném ra một lỗi số dư khó hiểu.
         */
        if (refund.signum() > 0) {
            ticket.setSessionRefundedAmount(
                    nvl(ticket.getSessionRefundedAmount()).add(refund));
            ticketRepository.save(ticket);
            walletService.refundToCustomerForTicket(ticket.getGymProfile().getId(),
                    ticket.getCustomer(), ticket.getId(), refund);
            loyaltyService.reconcileEarnedPoints(ticket, ticket.remainingBasePaid());
        }

        session.setCancelRefundAmount(refund.add(addonRefund));
        sessionLifecycle.transition(session, SessionStatus.CANCELLED_BY_CUSTOMER,
                "Khách huỷ, báo trước " + quote.hoursAhead() + "h — hoàn "
                        + quote.percent() + "% (" + refund + " đ)"
                        + (reason == null || reason.isBlank() ? "" : ". Lý do: " + clip(reason)));
        sessionRepository.save(session);

        if (groupId != null) {
            finalizeCancelledGroupTicket(ticket);
        }

        notificationDispatcher.sessionCancelledByCustomer(session, refund, quote.percent(),
                quote.hoursAhead());
        log.info("Customer {} cancelled session {} ({}h ahead) — refunded {}",
                customerUsername, sessionId, quote.hoursAhead(), refund);
        // Trả về ĐÚNG báo giá vừa dùng để chuyển tiền, không tính lại: tính lại
        // đọc đồng hồ lần thứ hai, và một mốc vừa trôi qua giữa hai lần đọc sẽ
        // làm thông báo cho khách nói một con số khác con số thật sự vào ví.
        var combinedQuote = new com.fitmatch.service.support.SessionCancelRefundCalculator.Quote(
                quote.hoursAhead(), quote.percent(), refund.add(addonRefund), quote.perDayValue());
        return com.fitmatch.dto.ticket.SessionCancellationQuote.of(session.getId(), combinedQuote,
                cancelRefundCalculator.tiersFor(ticket), null);
    }

    private void finalizeCancelledGroupTicket(Ticket ticket) {
        String reason = "Khách đã hủy suất lớp nhóm";
        if (ticket.remainingBasePaid().signum() == 0) {
            ticket.setSettlementStatus(SettlementStatus.REFUNDED);
            ticketLifecycle.transition(ticket, TicketStatus.REFUNDED, reason);
        } else {
            ticketLifecycle.transition(ticket, TicketStatus.USED_UP, reason);
            settlementService.settleTicketAfterFulfillment(ticket, reason);
        }
    }

    private com.fitmatch.dto.ticket.SessionCancellationQuote quoteOf(TrainingSession session,
                                                                     String blocker) {
        var base = cancelRefundCalculator.quote(session);
        var combined = new com.fitmatch.service.support.SessionCancelRefundCalculator.Quote(
                base.hoursAhead(), base.percent(), base.amount().add(nvl(addonService.quotedRefund(session))), base.perDayValue());
        return com.fitmatch.dto.ticket.SessionCancellationQuote.of(session.getId(),
                combined,
                cancelRefundCalculator.tiersFor(session.getTicket()),
                blocker);
    }

    /**
     * Vì sao buổi này KHÔNG huỷ được — null nghĩa là huỷ được.
     *
     * <p>Trả về chuỗi thay vì ném: cùng một phép kiểm phục vụ hai chỗ — báo giá
     * (cần lý do để hiện ra) và huỷ thật (cần ném 409). Viết hai lần thì sớm
     * muộn hai bên cũng nói khác nhau.
     *
     * <p>Ngày tập ĐANG DIỄN RA vẫn huỷ được, chỉ là hoàn 0% theo mốc — khác với
     * dời lịch (khoá cứng ở 00:00). Chặn hẳn thì khách bận đột xuất buổi sáng
     * không có cách nào báo cho gym biết, và ô lịch treo mãi ở SCHEDULED.
     */
    private String cancelBlocker(TrainingSession session) {
        Ticket ticket = session.getTicket();
        if (session.getCheckedInAt() != null || session.getCheckedOutAt() != null) {
            return "Buổi tập đã điểm danh, không thể hủy.";
        }
        if (session.getStatus() != SessionStatus.SCHEDULED) {
            return "Buổi tập không còn ở trạng thái đặt trước (hiện: " + session.getStatus() + ")";
        }
        if (session.getSessionDate().isBefore(LocalDate.now())) {
            return "Buổi tập đã qua ngày " + session.getSessionDate();
        }
        if (ticket.getStatus() != com.fitmatch.common.enums.TicketStatus.ACTIVE) {
            return "Vé không ở trạng thái sử dụng được (hiện: " + ticket.getStatus() + ")";
        }
        if (ticket.getSettlementStatus() != com.fitmatch.common.enums.SettlementStatus.HELD) {
            return "Tiền của vé đang ở trạng thái " + ticket.getSettlementStatus()
                    + " nên không hoàn được. Vui lòng liên hệ phòng gym.";
        }
        GroupClass group = session.getGroupClass();
        if (group != null) {
            LocalDateTime time = LocalDateTime.now(SessionSchedulingValidator.SCHEDULING_ZONE);
            if (group.getState() == GroupClass.State.CANCELLED
                    || !LocalDateTime.of(group.getClassDate(), group.getStartTime()).isAfter(time)) {
                return "Lớp đã hủy hoặc đã bắt đầu, không thể tự hủy suất.";
            }
            if (groupClasses.isAwaitingMinimumEnrollmentCancellation(group, time)) {
                return "Lớp thiếu học viên sau hạn chốt. Hệ thống sẽ tự hủy lớp và hoàn tiền vào ví FitMatch.";
            }
        }
        return null;
    }

    private static BigDecimal nvl(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    /**
     * Lý do huỷ được ghép vào ghi chú lịch sử, mà cả {@code status_reason} lẫn
     * {@code session_status_history.reason} đều dừng ở 500 ký tự. Controller đã
     * chặn ở 300, nhưng cắt lại ở đây để một lời gọi nội bộ nào đó về sau không
     * biến một chuỗi dài thành lỗi ghi CSDL giữa lúc đang chuyển tiền.
     */
    private static String clip(String reason) {
        return reason.length() <= 300 ? reason : reason.substring(0, 300);
    }

    private void assertEditableSession(TrainingSession session) {
        if (session.getGroupClass() != null) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "PT được phân công cho cả lớp");
        }
        if (session.getTicket().getStatus() != com.fitmatch.common.enums.TicketStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Vé không còn ở trạng thái sử dụng được");
        }
        if (session.isPtAddonPaid() && session.getTicket().getSettlementStatus() != com.fitmatch.common.enums.SettlementStatus.HELD) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Khoản PT đang được xử lý hoàn tiền hoặc tranh chấp");
        }
        if (session.getStatus() != SessionStatus.SCHEDULED) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "Buổi tập không còn ở trạng thái đặt trước (hiện: " + session.getStatus() + ")");
        }
    }

    private void lockPt(Long ptId) {
        ptProfileRepository.lockById(ptId)
                .orElseThrow(() -> new ResourceNotFoundException("PT profile", ptId));
    }

    private TrainingSession requireOwnedSession(String customerUsername, Long sessionId) {
        return sessionRepository.findByIdAndTicket_Customer_Username(sessionId, customerUsername)
                .orElseThrow(() -> new ResourceNotFoundException("Training session", sessionId));
    }
}
