package com.fitmatch.repository;

import com.fitmatch.entity.SessionPtAddon;
import com.fitmatch.common.enums.PtAddonStatus;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.time.*;
import java.math.BigDecimal;
import java.util.*;

public interface SessionPtAddonRepository extends JpaRepository<SessionPtAddon, Long> {
    Optional<SessionPtAddon> findBySession_IdAndIdempotencyKey(Long sessionId, String key);
    List<SessionPtAddon> findBySession_IdOrderByIdDesc(Long sessionId);
    List<SessionPtAddon> findBySession_IdAndStatus(Long sessionId, PtAddonStatus status);
    List<SessionPtAddon> findBySession_Ticket_IdAndStatus(Long ticketId, PtAddonStatus status);
    List<SessionPtAddon> findByPtProfile_IdInAndSessionDateBetweenAndStatusAndHoldExpiresAtAfter(
            Collection<Long> ptIds, LocalDate from, LocalDate to, PtAddonStatus status, LocalDateTime now);
    List<SessionPtAddon> findByPtProfile_IdAndSessionDateAndStatusAndHoldExpiresAtAfter(
            Long ptId, LocalDate date, PtAddonStatus status, LocalDateTime now);
    @Query("""
            select addon from SessionPtAddon addon
            where addon.session.gymBranch.id = :branchId and addon.sessionDate = :date
              and addon.status = com.fitmatch.common.enums.PtAddonStatus.PENDING_PAYMENT
              and addon.holdExpiresAt > :now and (addon.extraHours > 0 or addon.extraBlocks > 0)
            """)
    List<SessionPtAddon> findActiveExtensionHolds(@Param("branchId") Long branchId,
            @Param("date") LocalDate date, @Param("now") LocalDateTime now);
    @Query("select coalesce(sum(a.amount - a.refundedAmount), 0) from SessionPtAddon a "
            + "where a.session.ticket.id = :ticketId and a.status in "
            + "(com.fitmatch.common.enums.PtAddonStatus.APPLIED, com.fitmatch.common.enums.PtAddonStatus.REFUNDED)")
    BigDecimal remainingPaidForTicket(@Param("ticketId") Long ticketId);
    @Query("select coalesce(sum(a.amount - a.refundedAmount), 0) from SessionPtAddon a "
            + "where a.session.id = :sessionId and a.status in "
            + "(com.fitmatch.common.enums.PtAddonStatus.APPLIED, com.fitmatch.common.enums.PtAddonStatus.REFUNDED)")
    BigDecimal remainingPaidForSession(@Param("sessionId") Long sessionId);
}
