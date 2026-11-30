package com.fitmatch.repository;

import com.fitmatch.common.enums.PtCancellationStatus;
import com.fitmatch.entity.SessionPtCancellation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface SessionPtCancellationRepository extends JpaRepository<SessionPtCancellation, Long> {

    long countByFormerPtProfile_Id(Long ptId);

    Optional<SessionPtCancellation> findFirstByTrainingSession_IdAndStatusOrderByIdDesc(
            Long sessionId, PtCancellationStatus status);

    Optional<SessionPtCancellation> findFirstByTrainingSession_IdAndStatusInOrderByIdDesc(
            Long sessionId, Collection<PtCancellationStatus> statuses);

    List<SessionPtCancellation> findByTrainingSession_Ticket_Customer_UsernameAndStatusAndTrainingSession_StatusOrderByCreatedAtDesc(
            String username, PtCancellationStatus status, com.fitmatch.common.enums.SessionStatus sessionStatus);

    Page<SessionPtCancellation> findByTrainingSession_Ticket_GymProfile_User_UsernameOrderByCreatedAtDesc(
            String username, Pageable pageable);

    @Query("select c from SessionPtCancellation c where c.extensionStatus = :status "
            + "and c.status = com.fitmatch.common.enums.PtCancellationStatus.CREDIT_RESTORED "
            + "and c.trainingSession.status = com.fitmatch.common.enums.SessionStatus.PT_REBOOK_AVAILABLE "
            + "and c.trainingSession.ticket.status = com.fitmatch.common.enums.TicketStatus.ACTIVE "
            + "and c.trainingSession.ticket.settlementStatus in "
            + "(com.fitmatch.common.enums.SettlementStatus.HELD, com.fitmatch.common.enums.SettlementStatus.NONE) "
            + "order by c.extensionRequestedAt")
    Page<SessionPtCancellation> findByExtensionStatusOrderByExtensionRequestedAtAsc(@Param("status") String status, Pageable pageable);

    List<SessionPtCancellation> findByFormerPtProfile_IdInAndFormerSessionDateBetween(
            Collection<Long> ptIds, java.time.LocalDate from, java.time.LocalDate to);

    boolean existsByTrainingSession_Ticket_IdAndStatus(Long ticketId, PtCancellationStatus status);

    boolean existsByTrainingSession_Ticket_Id(Long ticketId);

    @Query("select count(c) > 0 from SessionPtCancellation c where c.formerPtProfile.id = :ptId "
            + "and c.formerSessionDate = :date and c.formerSlotStart < :ends "
            + "and (c.formerSlotEnd is null or c.formerSlotEnd > :starts)")
    boolean blocksSlot(@Param("ptId") Long ptId, @Param("date") java.time.LocalDate date,
            @Param("starts") java.time.LocalTime starts, @Param("ends") java.time.LocalTime ends);

    List<SessionPtCancellation> findByTrainingSession_IdInAndStatus(
            Collection<Long> sessionIds, PtCancellationStatus status);

    /**
     * Job chốt tự động: buổi tới ngày mà khách vẫn chưa quyết. Lọc theo ngày
     * tập của buổi chứ không theo ngày tạo — khách có bao nhiêu thời gian là do
     * đơn nghỉ được duyệt sớm hay muộn.
     */
    @Query("select c from SessionPtCancellation c join fetch c.trainingSession s "
            + "where c.status = :status and s.sessionDate <= :cutoff")
    List<SessionPtCancellation> findPendingDueBy(@Param("status") PtCancellationStatus status,
                                                 @Param("cutoff") java.time.LocalDate cutoff);

    /** Tổng đã hoàn lẻ của một vé — chốt chặn thứ hai cho bất biến tiền. */
    @Query("select coalesce(sum(c.refundAmount), 0) from SessionPtCancellation c "
            + "where c.trainingSession.ticket.id = :ticketId and c.status = :status")
    java.math.BigDecimal sumRefundedOfTicket(@Param("ticketId") Long ticketId,
                                             @Param("status") PtCancellationStatus status);
}
