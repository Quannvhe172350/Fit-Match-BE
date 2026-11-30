package com.fitmatch.service;

import com.fitmatch.common.enums.CatalogStatus;
import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.PaymentStatus;
import com.fitmatch.common.enums.PtStatus;
import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.common.enums.SettlementStatus;
import com.fitmatch.common.enums.TicketKind;
import com.fitmatch.common.enums.TicketStatus;
import com.fitmatch.common.enums.VerificationStatus;
import com.fitmatch.dto.ticket.GroupClassRequest;
import com.fitmatch.dto.ticket.GroupClassResponse;
import com.fitmatch.dto.ticket.TicketPurchaseResponse;
import com.fitmatch.dto.ticket.TicketResponse;
import com.fitmatch.dto.ticket.TrainingSessionResponse;
import com.fitmatch.entity.GroupClass;
import com.fitmatch.entity.GymBranch;
import com.fitmatch.entity.PaymentOrder;
import com.fitmatch.entity.Ticket;
import com.fitmatch.entity.TicketType;
import com.fitmatch.entity.TrainingSession;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.repository.GroupClassRepository;
import com.fitmatch.repository.PaymentOrderRepository;
import com.fitmatch.repository.GymBranchRepository;
import com.fitmatch.repository.PtAssignmentRepository;
import com.fitmatch.repository.PtProfileRepository;
import com.fitmatch.repository.TicketRepository;
import com.fitmatch.repository.TicketTypeRepository;
import com.fitmatch.repository.TrainingSessionRepository;
import com.fitmatch.repository.UserRepository;
import com.fitmatch.service.support.BranchCapacityValidator;
import com.fitmatch.service.support.GymPricingPolicy;
import com.fitmatch.service.support.NotificationDispatcher;
import com.fitmatch.service.support.PtSlotValidator;
import com.fitmatch.service.support.SessionLifecycle;
import com.fitmatch.service.support.SessionSchedulingValidator;
import com.fitmatch.service.support.TicketLifecycle;
import com.fitmatch.service.support.TicketPromotionReleaser;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class GroupClassService {
    private static final int MINIMUM_ENROLLMENT_CHECK_HOURS = 3;
    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final List<SessionStatus> ROSTER = List.of(SessionStatus.SCHEDULED, SessionStatus.DONE);

    private final GroupClassRepository classes;
    private final GymBranchRepository branches;
    private final PtProfileRepository trainers;
    private final PtAssignmentRepository assignments;
    private final UserRepository users;
    private final TicketTypeRepository ticketTypes;
    private final TicketRepository tickets;
    private final TrainingSessionRepository sessions;
    private final PaymentService payments;
    private final PtSlotValidator slots;
    private final BranchCapacityValidator branchCapacity;
    private final GymPricingPolicy pricingPolicy;
    private final SessionLifecycle sessionLifecycle;
    private final NotificationDispatcher notifications;
    private final EntityManager database;
    private final PaymentOrderRepository orders;
    private final TicketRefundService refunds;
    private final TicketLifecycle ticketLifecycle;
    private final TicketPromotionReleaser promotions;

    public enum CatalogKind { DAY, PACKAGE, GROUP }

    @Transactional(readOnly = true)
    public org.springframework.data.domain.Page<com.fitmatch.dto.ticket.MarketplaceTicketTypeResponse> publicCatalog(
            CatalogKind kind, String keyword, String city, String district, Long branchId,
            BigDecimal minPrice, BigDecimal maxPrice,
            org.springframework.data.domain.Pageable pageable) {
        var now = now();
        var cutoff = now.plusHours(MINIMUM_ENROLLMENT_CHECK_HOURS);
        var sort = org.springframework.data.domain.Sort.by(pageable.getSort().stream().map(order -> {
            String property = switch (order.getProperty()) {
                case "price" -> "catalogPrice";
                case "id", "dayCount" -> order.getProperty();
                default -> throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Unsupported catalog sort");
            };
            return order.withProperty(property);
        }).toList());
        if (sort.getOrderFor("id") == null) {
            sort = sort.and(org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "id"));
        }
        var page = org.springframework.data.domain.PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort);
        TicketKind ticketKind = kind == CatalogKind.DAY ? TicketKind.DAY
                : kind == CatalogKind.PACKAGE ? TicketKind.PACKAGE : null;
        return ticketTypes.searchMarketplaceCatalog(kind != CatalogKind.GROUP, ticketKind == null, ticketKind,
                cleanFilter(keyword), cleanFilter(city), cleanFilter(district), branchId, minPrice, maxPrice,
                now.toLocalDate(), now.toLocalTime(), cutoff.toLocalDate(), cutoff.toLocalTime(), ROSTER, page).map(entry -> {
                    GroupClass group = entry.getGroupClass();
                    GroupClassResponse publicGroup = group == null ? null : response(group, now);
                    return com.fitmatch.dto.ticket.MarketplaceTicketTypeResponse.of(entry.getTicketType(), publicGroup);
                });
    }

    @Transactional(readOnly = true)
    public List<TicketTypeRepository.CatalogBranch> publicCatalogBranches(String city, String district) {
        var now = now();
        var cutoff = now.plusHours(MINIMUM_ENROLLMENT_CHECK_HOURS);
        return ticketTypes.listGroupCatalogBranches(cleanFilter(city), cleanFilter(district),
                now.toLocalDate(), now.toLocalTime(), cutoff.toLocalDate(), cutoff.toLocalTime(), ROSTER);
    }

    private static String cleanFilter(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    @Transactional(readOnly = true)
    public List<GroupClassResponse> publicClasses(Long gymId) {
        var now = now();
        return classes.findByGymBranch_GymProfile_IdAndClassDateGreaterThanEqualOrderByClassDateAscStartTimeAsc(
                        gymId, now.toLocalDate()).stream()
                .filter(group -> isOpen(group, now))
                .map(group -> response(group, now))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<GroupClassResponse> gymClasses(String username, LocalDate from, LocalDate to) {
        if (from != null || to != null) {
            validateRange(from, to);
        }
        var records = from == null
                ? classes.findByGymBranch_GymProfile_User_UsernameOrderByClassDateDescStartTimeAsc(username)
                : classes.findByGymBranch_GymProfile_User_UsernameAndClassDateBetweenOrderByClassDateAscStartTimeAsc(
                        username, from, to);
        LocalDateTime now = now();
        return records.stream()
                .filter(group -> !group.isDeleted())
                .map(group -> response(group, now))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<GroupClassResponse> trainerClasses(String username, LocalDate from, LocalDate to) {
        validateRange(from, to);
        return classes.findByPtProfile_User_UsernameAndClassDateBetweenAndStateNotOrderByClassDateAscStartTimeAsc(
                        username, from, to, GroupClass.State.CANCELLED).stream()
                .map(group -> response(group, now()))
                .toList();
    }

    public GroupClassResponse create(String username, GroupClassRequest request) {
        GymBranch branch = ownedBranch(username, request.branchId());
        TicketType type = ticketTypes.save(TicketType.builder()
                .gymProfile(branch.getGymProfile())
                .kind(TicketKind.DAY)
                .dayCount(1)
                .name(request.name().strip())
                .description(request.description() == null ? null : request.description().strip())
                .minutesPerDay(request.durationMinutes())
                .price(request.price())
                .ptSurchargePerDay(request.trainerPrice())
                .active(false)
                .status(CatalogStatus.ARCHIVED)
                .build());
        GroupClass group = GroupClass.builder().ticketType(type).state(GroupClass.State.OPEN).build();
        configure(group, branch, request);
        return response(classes.save(group), now());
    }

    public GroupClassResponse update(String username, Long id, GroupClassRequest request) {
        GroupClass group = lock(id);
        requireGymOwner(group, username);
        requireEditable(group);
        configure(group, ownedBranch(username, request.branchId()), request);
        group.getTicketType().setName(group.getClassName());
        group.getTicketType().setDescription(request.description() == null ? null : request.description().strip());
        group.getTicketType().setPrice(request.price());
        group.getTicketType().setPtSurchargePerDay(request.trainerPrice());
        group.getTicketType().setMinutesPerDay(group.getDurationMinutes());
        return response(group, now());
    }

    public void delete(String username, Long id) {
        GroupClass group = lock(id);
        requireGymOwner(group, username);
        if (group.isDeleted()) return;
        if (!canDelete(group, now())) {
            throw conflict("Chỉ xóa được vé nhóm chưa có lịch học viên hoặc thanh toán đang chờ.");
        }
        group.setState(GroupClass.State.CANCELLED);
        group.setDeleted(true);
    }

    public GroupClassResponse close(String username, Long id) {
        GroupClass group = lock(id);
        requireGymOwner(group, username);
        if (group.getState() != GroupClass.State.OPEN || !startsAfter(group, now())) {
            throw conflict("Chỉ có thể đóng buổi lớp sắp diễn ra đang mở");
        }
        group.setState(hasCommitments(group)
                ? GroupClass.State.CLOSED : GroupClass.State.CANCELLED);
        return response(group, now());
    }

    public GroupClassResponse cancel(String username, Long id) {
        GroupClass group = lock(id);
        requireGymOwner(group, username);
        LocalDateTime now = now();
        if (group.getState() == GroupClass.State.CANCELLED) {
            return response(group, now);
        }
        if (!startsAfter(group, now)) {
            throw conflict("Chỉ có thể hủy lớp trước giờ bắt đầu");
        }
        cancelGroup(group, now, "Phòng gym hủy lớp trước giờ bắt đầu");
        return response(group, now);
    }

    @Transactional(readOnly = true)
    public List<Long> classesDueForStartCheck() {
        LocalDateTime now = now();
        LocalDateTime cutoff = now.plusHours(MINIMUM_ENROLLMENT_CHECK_HOURS);
        return classes.findClassesDueForEvaluation(now.toLocalDate(), now.toLocalTime(),
                cutoff.toLocalDate(), cutoff.toLocalTime(), GroupClass.State.CANCELLED, ROSTER);
    }

    public void evaluateStart(Long id) {
        GroupClass group = lock(id);
        LocalDateTime now = now();
        if (group.getStartCheckedAt() != null || group.getState() == GroupClass.State.CANCELLED
                || startsAfter(group, now.plusHours(MINIMUM_ENROLLMENT_CHECK_HOURS))) {
            return;
        }
        if (hasTooFewParticipants(group)) {
            cancelGroup(group, now, "Lớp không đủ số học viên tối thiểu");
            return;
        }
        if (startsAfter(group, now)) {
            return;
        }
        if (!gymAvailable(group.getGymBranch()) || !ptAvailable(group)) {
            cancelGroup(group, now, "Phòng gym hoặc PT không còn phục vụ được lớp");
            return;
        }
        group.setState(GroupClass.State.CLOSED);
        group.setStartCheckedAt(now);
        cancelPendingSeats(group, "Lớp đã bắt đầu");
    }

    @Transactional(readOnly = true)
    public void requireCanAttend(GroupClass group, LocalDateTime now) {
        if (group == null) {
            return;
        }
        if (group.getState() == GroupClass.State.CANCELLED || startsAfter(group, now)
                || (group.getStartCheckedAt() == null
                    && (!gymAvailable(group.getGymBranch()) || !ptAvailable(group)))) {
            throw conflict("Chỉ điểm danh cho lớp đang diễn ra");
        }
        if (group.getStartCheckedAt() == null
                && sessions.countByGroupClass_IdAndStatusIn(group.getId(), ROSTER) < group.getMinParticipants()) {
            throw conflict("Lớp chưa đủ số học viên tối thiểu");
        }
    }

    private void cancelGroup(GroupClass group, LocalDateTime now, String reason) {
        group.setState(GroupClass.State.CANCELLED);
        group.setStartCheckedAt(now);
        cancelPendingSeats(group, reason);

        for (TrainingSession session : sessions.findByGroupClass_IdAndStatusInOrderById(
                group.getId(), List.of(SessionStatus.SCHEDULED))) {
            Ticket ticket = session.getTicket();
            database.refresh(ticket, LockModeType.PESSIMISTIC_WRITE);
            database.refresh(session, LockModeType.PESSIMISTIC_WRITE);
            if (session.getStatus() != SessionStatus.SCHEDULED) {
                continue;
            }
            sessionLifecycle.transition(session, SessionStatus.CANCELLED, reason);
            refunds.refundCancelledGroupSeat(ticket, reason);
            notifications.groupClassCancelled(session, reason);
        }
    }

    private void cancelPendingSeats(GroupClass group, String reason) {
        for (Ticket ticket : tickets.findByGroupClass_IdAndStatusOrderById(group.getId(), TicketStatus.PENDING_PAYMENT)) {
            var order = orders.findByTicket_Id(ticket.getId()).orElse(null);
            if (order != null) {
                database.refresh(order, LockModeType.PESSIMISTIC_WRITE);
            }
            database.refresh(ticket, LockModeType.PESSIMISTIC_WRITE);
            if (ticket.getStatus() != TicketStatus.PENDING_PAYMENT) {
                continue;
            }
            if (order != null && order.getStatus() == PaymentStatus.PENDING) {
                order.setStatus(PaymentStatus.CANCELLED);
            }
            ticketLifecycle.transition(ticket, TicketStatus.CANCELLED, reason);
            promotions.release(ticket);
            notifications.ticketPaymentFailed(ticket, reason);
        }
    }

    @Transactional(readOnly = true)
    public List<TrainingSessionResponse> roster(String username, Long id, boolean trainer) {
        GroupClass group = classes.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Group class", id));
        if (trainer) {
            if (!group.getPtProfile().getUser().getUsername().equals(username)) {
                throw new ResourceNotFoundException("Group class", id);
            }
        } else {
            requireGymOwner(group, username);
        }
        return sessions.findByGroupClass_IdAndStatusInOrderById(id, ROSTER).stream()
                .map(TrainingSessionResponse::forPt)
                .toList();
    }

    public TicketPurchaseResponse checkout(String username, Long id) {
        GroupClass group = lock(id);
        LocalDateTime now = now();
        if (!isOpen(group, now)) {
            throw conflict("Lớp này đã ngừng nhận đăng ký");
        }
        var customer = users.findByUsername(username)
                .orElseThrow(() -> new ResourceNotFoundException("User", username));
        var pending = tickets.findPendingGroupSeat(id, customer.getId(), now);
        if (pending.isPresent()) {
            Ticket existing = pending.get();
            return TicketPurchaseResponse.builder().ticket(TicketResponse.of(existing))
                    .paymentOrder(payments.getForTicketCustomer(existing.getId(), username)).build();
        }
        requireSeat(group, customer.getId(), now);
        branchCapacity.assertAvailable(sessionFor(group, null));
        Ticket ticket = tickets.save(Ticket.builder()
                .customer(customer)
                .ticketType(group.getTicketType())
                .gymProfile(group.getGymBranch().getGymProfile())
                .gymBranch(group.getGymBranch())
                .groupClass(group)
                .kind(TicketKind.DAY)
                .dayCount(1)
                .minutesPerDay(group.getDurationMinutes())
                .withPt(true)
                .unitPrice(group.getTicketType().getPrice())
                .ptSurchargePerDay(group.getTicketType().getPtSurchargePerDay())
                .totalAmount(group.getSeatPrice())
                .payableAmount(group.getSeatPrice())
                .status(TicketStatus.PENDING_PAYMENT)
                .expiresAt(group.getClassDate().atTime(LocalTime.MAX.withNano(0)))
                .build());
        return TicketPurchaseResponse.builder().ticket(TicketResponse.of(ticket))
                .paymentOrder(payments.createOrderForTicket(ticket)).build();
    }

    // Webhook and reconciliation use the same class lock as checkout and transfer.
    public boolean hasValidPaymentHold(PaymentOrder order) {
        Ticket ticket = order.getTicket();
        GroupClass group = lock(ticket.getGroupClass().getId());
        database.refresh(order, LockModeType.PESSIMISTIC_WRITE);
        database.refresh(ticket);
        LocalDateTime now = now();
        return order.getStatus() == PaymentStatus.PENDING && order.getExpiresAt().isAfter(now)
                && ticket.getStatus() == TicketStatus.PENDING_PAYMENT
                && group.getState() != GroupClass.State.CANCELLED && canAcceptEnrollment(group, now);
    }

    public void confirmSeat(Ticket ticket) {
        if (ticket.getGroupClass() == null) {
            return;
        }
        GroupClass group = ticket.getGroupClass();
        TrainingSession session = sessions.save(sessionFor(group, ticket));
        ticket.setStartDate(group.getClassDate());
        notifications.sessionBooked(session);
    }

    @Transactional(readOnly = true)
    public List<GroupClassResponse> alternatives(String username, Long sessionId) {
        TrainingSession session = ownedSession(username, sessionId);
        LocalDateTime now = now();
        requireTransferable(session, now);
        GroupClass source = session.getGroupClass();
        return classes.findByGymBranch_GymProfile_IdAndClassDateGreaterThanEqualOrderByClassDateAscStartTimeAsc(
                        session.getTicket().getGymProfile().getId(), now.toLocalDate()).stream()
                .filter(group -> matches(source, group) && isOpen(group, now))
                .map(group -> response(group, now))
                .filter(group -> group.seatsLeft() > 0)
                .toList();
    }

    public TrainingSessionResponse transfer(String username, Long sessionId, Long destinationId) {
        TrainingSession session = ownedSession(username, sessionId);
        Long sourceId = session.getGroupClass().getId();
        if (sourceId.equals(destinationId)) {
            throw conflict("Chọn một buổi lớp khác");
        }
        GroupClass first = lock(Math.min(sourceId, destinationId));
        GroupClass second = lock(Math.max(sourceId, destinationId));
        GroupClass source = sourceId.equals(first.getId()) ? first : second;
        GroupClass destination = sourceId.equals(first.getId()) ? second : first;
        database.refresh(session.getTicket(), LockModeType.PESSIMISTIC_WRITE);
        database.refresh(session, LockModeType.PESSIMISTIC_WRITE);
        LocalDateTime now = now();
        if (!sourceId.equals(session.getGroupClass().getId()) || source.getState() == GroupClass.State.CANCELLED) {
            throw conflict("Lịch lớp đã thay đổi, vui lòng tải lại");
        }
        requireTransferable(session, now);

        if (!matches(source, destination) || !isOpen(destination, now)) {
            throw conflict("Chọn lớp đang mở, cùng loại, thời lượng và giá trong cùng chuỗi");
        }
        requireSeat(destination, session.getTicket().getCustomer().getId(), now);
        moveSession(session, destination);
        branchCapacity.assertAvailable(session);
        Ticket ticket = session.getTicket();
        ticket.setGroupClass(destination);
        ticket.setGymBranch(destination.getGymBranch());
        ticket.setStartDate(destination.getClassDate());
        ticket.setExpiresAt(destination.getClassDate().atTime(LocalTime.MAX.withNano(0)));
        session.setGymAcknowledgedAt(null);
        session.setPtAcknowledgedAt(null);
        sessionLifecycle.recordNote(session, "Chuyển lớp " + source.getId() + " → " + destination.getId());
        notifications.sessionRescheduled(session, source.getClassDate());
        if (!source.getPtProfile().getId().equals(destination.getPtProfile().getId())) {
            notifications.sessionPtReleased(session.getId(), source.getPtProfile().getUser(),
                    source.getClassDate(), source.getStartTime());
        }
        return TrainingSessionResponse.of(session);
    }

    private void configure(GroupClass group, GymBranch branch, GroupClassRequest request) {
        pricingPolicy.validate(request.price(), request.trainerPrice());
        BigDecimal seatPrice = request.price().add(request.trainerPrice());
        if (seatPrice.compareTo(BigDecimal.valueOf(GymPricingPolicy.MAX_PRICE)) > 0) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Tổng giá vé và PT vượt mức hỗ trợ");
        }
        if (request.minimum() > request.capacity()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Số người tối thiểu không được vượt số người tối đa");
        }
        if (!LocalDateTime.of(request.date(), request.startTime()).isAfter(now())) {
            throw conflict("Chọn giờ lớp chưa bắt đầu");
        }
        if (branch.getCapacity() != null && request.capacity() > branch.getCapacity()) {
            throw conflict("Số suất vượt sức chứa chi nhánh");
        }
        var pt = trainers.lockById(request.ptId())
                .orElseThrow(() -> new ResourceNotFoundException("PT profile", request.ptId()));
        if (pt.getGymProfile() == null || !branch.getGymProfile().getId().equals(pt.getGymProfile().getId())) {
            throw conflict("Chọn PT thuộc phòng gym của chi nhánh");
        }
        var slot = slots.resolveGroupSlot(pt.getId(), branch.getId(), request.date(),
                request.startTime(), request.durationMinutes(), group.getId());
        String name = request.name().strip();
        group.setClassName(name);
        group.setClassKey(name.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT));
        group.setGymBranch(branch);
        group.setPtProfile(pt);
        group.setClassDate(request.date());
        group.setStartTime(request.startTime());
        group.setEndTime(slot.endTime());
        group.setDurationMinutes(request.durationMinutes());
        group.setSeatPrice(seatPrice);
        group.setCapacity(request.capacity());
        group.setMinParticipants(request.minimum());
    }

    private GymBranch ownedBranch(String username, Long branchId) {
        var branch = branches.findByIdAndGymProfile_User_Username(branchId, username)
                .orElseThrow(() -> new ResourceNotFoundException("Branch", branchId));
        database.refresh(branch, LockModeType.PESSIMISTIC_WRITE);
        if (!gymAvailable(branch)) {
            throw conflict("Chi nhánh chưa được phép mở lớp");
        }
        return branch;
    }

    private GroupClass lock(Long id) {
        return classes.lockById(id).orElseThrow(() -> new ResourceNotFoundException("Group class", id));
    }

    public void lockForSeatCancellation(Long id) {
        database.refresh(lock(id), LockModeType.PESSIMISTIC_WRITE);
    }

    @Transactional(readOnly = true)
    public boolean isAwaitingMinimumEnrollmentCancellation(GroupClass group, LocalDateTime time) {
        return group.getStartCheckedAt() == null
                && !startsAfter(group, time.plusHours(MINIMUM_ENROLLMENT_CHECK_HOURS))
                && hasTooFewParticipants(group);
    }

    private void requireGymOwner(GroupClass group, String username) {
        if (!group.getGymBranch().getGymProfile().getUser().getUsername().equals(username)) {
            throw new ResourceNotFoundException("Group class", group.getId());
        }
    }

    private void requireEditable(GroupClass group) {
        if (group.isDeleted() || group.getState() != GroupClass.State.OPEN
                || !startsAfter(group, now()) || hasCommitments(group)) {
            throw conflict("Chỉ có thể sửa lớp sắp diễn ra chưa có suất đăng ký");
        }
    }

    private boolean hasCommitments(GroupClass group) {
        return tickets.countPendingGroupSeats(group.getId(), now()) > 0
                || sessions.existsByGroupClass_Id(group.getId());
    }

    private boolean canDelete(GroupClass group, LocalDateTime time) {
        return (group.getState() == GroupClass.State.CANCELLED || startsAfter(group, time))
                && !hasCommitments(group);
    }

    private GroupClassResponse response(GroupClass group, LocalDateTime now) {
        long confirmed = sessions.countByGroupClass_IdAndStatusIn(group.getId(), ROSTER);
        long occupied = tickets.countPendingGroupSeats(group.getId(), now) + confirmed;
        boolean editable = group.getState() == GroupClass.State.OPEN && startsAfter(group, now)
                && occupied == 0 && !sessions.existsByGroupClass_Id(group.getId());
        boolean deletable = !group.isDeleted() && (group.getState() == GroupClass.State.CANCELLED || startsAfter(group, now))
                && occupied == 0 && !sessions.existsByGroupClass_Id(group.getId());
        return GroupClassResponse.of(group, occupied, confirmed, editable, deletable);
    }

    private long occupied(Long id, LocalDateTime now) {
        return tickets.countPendingGroupSeats(id, now) + sessions.countByGroupClass_IdAndStatusIn(id, ROSTER);
    }

    private void requireSeat(GroupClass group, Long customerId, LocalDateTime now) {
        Long id = group.getId();
        if (sessions.existsByGroupClass_IdAndTicket_Customer_IdAndStatusIn(id, customerId, ROSTER)
                || tickets.findPendingGroupSeat(id, customerId, now).isPresent()) {
            throw conflict("Bạn đã có suất trong buổi này");
        }
        if (occupied(id, now) >= group.getCapacity()) {
            throw conflict("Lớp đã hết chỗ");
        }
    }

    private TrainingSession ownedSession(String username, Long id) {
        return sessions.findById(id)
                .filter(session -> session.getGroupClass() != null
                        && session.getTicket().getCustomer().getUsername().equals(username))
                .orElseThrow(() -> new ResourceNotFoundException("Group session", id));
    }

    private static boolean matches(GroupClass source, GroupClass target) {
        return !Objects.equals(source.getId(), target.getId())
                && source.getGymBranch().getGymProfile().getId().equals(target.getGymBranch().getGymProfile().getId())
                && source.getClassKey().equals(target.getClassKey())
                && source.getDurationMinutes() == target.getDurationMinutes()
                && source.getSeatPrice().compareTo(target.getSeatPrice()) == 0
                && source.getTicketType().getPrice().compareTo(target.getTicketType().getPrice()) == 0;
    }

    private static void requireTransferable(TrainingSession session, LocalDateTime now) {
        SettlementStatus settlement = session.getTicket().getSettlementStatus();
        if (session.getStatus() != SessionStatus.SCHEDULED || session.getTicket().getStatus() != TicketStatus.ACTIVE
                || session.getCheckedInAt() != null
                || (settlement != SettlementStatus.HELD && settlement != SettlementStatus.NONE)) {
            throw conflict("Chỉ đổi được suất đang có lịch");
        }
        if (SessionSchedulingValidator.hasMissedRescheduleDeadline(session, now)) {
            throw conflict("Cần đổi suất trước giờ bắt đầu lớp ít nhất 12 giờ");
        }
    }

    private static TrainingSession sessionFor(GroupClass group, Ticket ticket) {
        var session = TrainingSession.builder().ticket(ticket).dayIndex(1).status(SessionStatus.SCHEDULED).build();
        moveSession(session, group);
        return session;
    }

    private static void moveSession(TrainingSession session, GroupClass group) {
        session.setGymBranch(group.getGymBranch());
        session.setGroupClass(group);
        session.setSessionDate(group.getClassDate());
        session.setPtProfile(group.getPtProfile());
        session.setPtSlotStart(group.getStartTime());
        session.setPtSlotEnd(group.getEndTime());
    }

    private boolean isOpen(GroupClass group, LocalDateTime now) {
        return group.getState() == GroupClass.State.OPEN && canAcceptEnrollment(group, now);
    }

    private boolean canAcceptEnrollment(GroupClass group, LocalDateTime now) {
        return startsAfter(group, now) && gymAvailable(group.getGymBranch()) && ptAvailable(group)
                && (startsAfter(group, now.plusHours(MINIMUM_ENROLLMENT_CHECK_HOURS))
                    || !hasTooFewParticipants(group));
    }

    private boolean hasTooFewParticipants(GroupClass group) {
        return sessions.countByGroupClass_IdAndStatusIn(group.getId(), ROSTER) < group.getMinParticipants();
    }

    private boolean ptAvailable(GroupClass group) {
        return group.getPtProfile().getStatus() == PtStatus.ACTIVE && group.getPtProfile().isActive()
                && group.getPtProfile().hasVerifiedEmail()
                && assignments.existsByPtProfile_IdAndGymBranch_Id(group.getPtProfile().getId(), group.getGymBranch().getId());
    }

    private static boolean startsAfter(GroupClass group, LocalDateTime now) {
        return LocalDateTime.of(group.getClassDate(), group.getStartTime()).isAfter(now);
    }

    private static boolean gymAvailable(GymBranch branch) {
        return branch.isActive() && branch.getGymProfile().isActive()
                && branch.getGymProfile().getVerificationStatus() == VerificationStatus.APPROVED;
    }

    private static void validateRange(LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from) || to.isAfter(from.plusDays(62))) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Chọn khoảng lịch không quá 63 ngày");
        }
    }

    private static BusinessException conflict(String message) {
        return new BusinessException(ErrorCode.INVALID_STATE, message);
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(VIETNAM);
    }
}
