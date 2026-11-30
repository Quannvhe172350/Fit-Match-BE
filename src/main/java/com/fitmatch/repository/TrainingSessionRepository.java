package com.fitmatch.repository;

import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.entity.TrainingSession;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface TrainingSessionRepository extends JpaRepository<TrainingSession, Long> {

    @Query("""
            select g from GroupClass g
            where g.ptProfile.id in :ptIds and g.classDate between :from and :to
                and g.state <> com.fitmatch.entity.GroupClass$State.CANCELLED
            """)
    List<com.fitmatch.entity.GroupClass> occupyingGroupClasses(Collection<Long> ptIds, LocalDate from, LocalDate to);

    @Query("""
            select p from PaymentOrder p join fetch p.ticket t join fetch t.groupClass g
            where g.gymBranch.id = :branchId and g.classDate = :date
                and t.status = com.fitmatch.common.enums.TicketStatus.PENDING_PAYMENT
                and p.status = com.fitmatch.common.enums.PaymentStatus.PENDING and p.expiresAt > :now
            """)
    List<com.fitmatch.entity.PaymentOrder> pendingGroupCapacity(Long branchId, LocalDate date,
                                                             java.time.LocalDateTime now);

    long countByGroupClass_IdAndStatusIn(Long groupId, List<SessionStatus> statuses);

    boolean existsByGroupClass_Id(Long groupId);

    boolean existsByGroupClass_IdAndTicket_Customer_IdAndStatusIn(Long groupId, Long customerId,
                                                                 List<SessionStatus> statuses);

    List<TrainingSession> findByGroupClass_IdAndStatusInOrderById(Long groupId, List<SessionStatus> statuses);


    List<TrainingSession> findByTicket_IdOrderByDayIndexAsc(Long ticketId);

    @Query("select coalesce(max(s.dayIndex), 0) from TrainingSession s where s.ticket.id = :ticketId")
    int maxDayIndex(@Param("ticketId") Long ticketId);

    /**
     * V94: một vé đã có buổi nào ở đúng ngày này chưa (bỏ qua chính buổi đang
     * sửa). Dùng khi dời ngày của vé GÓI — hai ngày của cùng một vé rơi vào một
     * ngày là vô nghĩa, mà unique key {@code uk_session_ticket_day} không bắt
     * được vì nó khoá theo (vé, day_index) chứ không theo ngày.
     */
    boolean existsByTicket_IdAndSessionDateAndStatusNotAndIdNot(
            Long ticketId, java.time.LocalDate sessionDate,
            com.fitmatch.common.enums.SessionStatus excludedStatus, Long excludedId);

    Optional<TrainingSession> findByIdAndTicket_Customer_Username(Long id, String username);

    Optional<TrainingSession> findByIdAndPtProfile_User_Username(Long id, String username);

    boolean existsByTicket_IdAndSessionDateAndStatusInAndIdNot(
            Long ticketId, LocalDate sessionDate, Collection<SessionStatus> statuses, Long excludedId);

    Optional<TrainingSession> findByIdAndTicket_GymProfile_User_Username(Long id, String username);

    boolean existsByTicket_TicketType_IdAndStatus(Long ticketTypeId, SessionStatus status);

    boolean existsByTicket_IdAndStatus(Long ticketId, SessionStatus status);

    @Query("select count(h) > 0 from SessionStatusHistory h where h.session.ticket.id = :ticketId and h.toStatus = :status")
    boolean hasStatusInHistory(@Param("ticketId") Long ticketId, @Param("status") SessionStatus status);

    /** Số ngày của vé đã được đặt (không tính ngày bị huỷ) — chặn đặt vượt dayCount. */
    long countByTicket_IdAndStatusNot(Long ticketId, SessionStatus status);

    /**
     * Số ngày đã xếp của NHIỀU vé trong một truy vấn — cho danh sách "Vé của tôi".
     *
     * <p>Không dùng {@link #countByTicket_IdAndStatusNot} lặp theo từng vé: một
     * trang 50 vé sẽ thành 50 truy vấn. Trả về các cặp (ticketId, count); vé chưa
     * xếp ngày nào KHÔNG có dòng nào nên bên gọi phải mặc định 0.
     */
    @Query("select s.ticket.id, count(s) from TrainingSession s "
            + "where s.ticket.id in :ticketIds and s.status <> :excluded group by s.ticket.id")
    List<Object[]> countScheduledByTicketIds(@Param("ticketIds") List<Long> ticketIds,
                                             @Param("excluded") SessionStatus excluded);

    /** Lịch quản lý của gym: đọc đúng khoảng ngày đang xem, không tải rồi gom ở client. */
    List<TrainingSession> findByGymBranch_IdAndSessionDateBetweenAndStatusInOrderBySessionDateAscPtSlotStartAsc(
            Long branchId, LocalDate from, LocalDate to, Collection<SessionStatus> statuses);

    /** PtSlotValidator: các buổi đã chiếm chỗ của một PT trong ngày. */
    List<TrainingSession> findByPtProfile_IdAndSessionDateAndStatusIn(
            Long ptProfileId, LocalDate date, Collection<SessionStatus> statuses);

    /**
     * Lưới ngày x giờ: ô nào đã bị đặt, lấy trong MỘT truy vấn cho cả nhóm PT và
     * cả khoảng ngày — hỏi từng PT từng ngày là 300 query cho một lưới 10 PT x 30 ngày.
     */
    List<TrainingSession> findByPtProfile_IdInAndSessionDateBetweenAndStatusIn(
            Collection<Long> ptProfileIds, LocalDate from, LocalDate to,
            Collection<SessionStatus> statuses);

    /** Chống đặt trùng khung giờ của cùng một PT. */
    boolean existsByPtProfile_IdAndSessionDateAndPtSlotStartAndStatusIn(
            Long ptProfileId, LocalDate date, java.time.LocalTime slotStart,
            Collection<SessionStatus> statuses);

    /** Lịch của khách + cảnh báo trùng ngày (câu 29). */
    List<TrainingSession> findByTicket_Customer_UsernameAndSessionDateBetweenAndStatusInOrderBySessionDateAsc(
            String username, LocalDate from, LocalDate to, Collection<SessionStatus> statuses);

    /** Lịch dạy của PT đang đăng nhập. */
    List<TrainingSession> findByPtProfile_User_UsernameAndSessionDateBetweenAndStatusInOrderBySessionDateAscPtSlotStartAsc(
            String username, LocalDate from, LocalDate to, Collection<SessionStatus> statuses);

    /** SessionCompletionJob: buổi còn SCHEDULED nhưng ngày tập đã trôi qua. */
    List<TrainingSession> findByStatusAndSessionDateBefore(SessionStatus status, LocalDate cutoff);

    /** Duyệt hoàn tiền: huỷ mọi buổi tương lai của vé (câu 12). */
    List<TrainingSession> findByTicket_IdAndStatusAndSessionDateGreaterThanEqual(
            Long ticketId, SessionStatus status, LocalDate from);

    /** UC-023: thống kê hiệu suất PT — số buổi đã dạy xong / bị huỷ. */
    long countByPtProfile_IdAndStatus(Long ptProfileId, SessionStatus status);

    long countByPtProfile_IdAndStatusIn(Long ptProfileId, java.util.Collection<SessionStatus> statuses);

    long countByPtProfile_IdAndPtAttendanceStatus(Long ptProfileId, com.fitmatch.common.enums.AttendanceStatus status);

    @Query("select count(s) from TrainingSession s where s.ptProfile.id = :ptId and "
            + "(s.status = com.fitmatch.common.enums.SessionStatus.DONE "
            + "or s.ptAttendanceStatus = com.fitmatch.common.enums.AttendanceStatus.ABSENT)")
    long countPastPtAttendance(@Param("ptId") Long ptId);

    long countByPtProfile_IdAndGymBranch_IdAndGroupClassIsNullAndStatusAndSessionDateGreaterThanEqual(
            Long ptProfileId, Long branchId, SessionStatus status, LocalDate from);

    /** P1-17: không cho tắt chi nhánh khi còn buổi tập đã đặt trong tương lai. */
    long countByGymBranch_IdAndGroupClassIsNullAndStatusAndSessionDateGreaterThanEqual(
            Long branchId, SessionStatus status, LocalDate from);

    /** Guard gỡ PT khỏi chi nhánh / thu hẹp lịch rảnh: PT còn buổi tương lai không. */
    long countByPtProfile_IdAndGroupClassIsNullAndStatusAndSessionDateGreaterThanEqual(
            Long ptProfileId, SessionStatus status, LocalDate from);

    /** Guard thu hẹp lịch rảnh: buổi tương lai của PT, để đối chiếu khung giờ còn khai. */
    List<TrainingSession> findByPtProfile_IdAndStatusAndSessionDateGreaterThanEqual(
            Long ptProfileId, SessionStatus status, LocalDate from);
}
