package com.fitmatch.repository;

import com.fitmatch.common.enums.CatalogStatus;
import com.fitmatch.common.enums.TicketKind;
import com.fitmatch.entity.GroupClass;
import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.entity.TicketType;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface TicketTypeRepository extends JpaRepository<TicketType, Long> {

    Page<TicketType> findByGymProfile_User_Username(String username, Pageable pageable);

    @Query("""
            select t from TicketType t where t.gymProfile.id = :gymProfileId
              and not exists (select 1 from GroupClass g where g.ticketType = t)
            order by t.id desc
            """)
    List<TicketType> findByGymProfile_IdOrderByIdDesc(Long gymProfileId);

    @Query("""
            select t from TicketType t where t.id = :id and t.gymProfile.user.username = :username
              and not exists (select 1 from GroupClass g where g.ticketType = t)
            """)
    Optional<TicketType> findByIdAndGymProfile_User_Username(Long id, String username);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TicketType t where t.id = :id and t.gymProfile.user.username = :username")
    Optional<TicketType> lockOwned(@Param("id") Long id, @Param("username") String username);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select t from TicketType t where t.id = :id")
    Optional<TicketType> lockForScheduling(@Param("id") Long id);

    /**
     * Marketplace: vé đang bán tại một chi nhánh. Đi qua bảng nối nên phải
     * {@code distinct} — một loại vé chỉ được xuất hiện một lần dù gắn nhiều chi nhánh.
     */
    List<TicketType> findDistinctByBranches_GymBranch_IdAndStatusAndActiveTrue(
            Long branchId, CatalogStatus status);

    /** Kiểm tra vé còn bán ở chi nhánh khách chọn hay không, trước khi cho mua. */
    boolean existsByIdAndBranches_GymBranch_Id(Long ticketTypeId, Long branchId);

    /**
     * Marketplace: duyệt vé đang bán TRÊN TOÀN SÀN, lọc theo loại/khu vực/giá.
     *
     * <p>Trước đây FE không có endpoint này nên trang /packages phải tìm 100 gym
     * rồi gọi catalog của từng gym (fan-out 100 request, 6 luồng song song) và
     * chỉ quét được một phần sàn — trang phải hiện cảnh báo "mới quét N gym".
     * Gộp về một truy vấn thì bộ lọc và phân trang mới đúng trên toàn tập.
     *
     * <p>{@code distinct} là bắt buộc: một loại vé bán ở nhiều chi nhánh sẽ nhân
     * dòng qua bảng nối.
     *
     * <p>Lọc theo trạng thái GYM chứ không chỉ trạng thái vé — cùng luật với
     * {@code GymProfileSpecifications.visibleOnMarketplace()}. Thiếu điều kiện này
     * thì vé của gym chưa duyệt hoặc đang tắt vẫn nằm trên trang duyệt vé công
     * khai; khách mua xong mới biết vì validator đặt lịch từ chối với lý do
     * "Phòng gym hiện không nhận đặt lịch".
     */
    @Query("""
            select distinct t from TicketType t
            join t.gymProfile g
            where t.status = com.fitmatch.common.enums.CatalogStatus.PUBLISHED
              and t.active = true
              and g.verificationStatus = com.fitmatch.common.enums.VerificationStatus.APPROVED
              and g.active = true
              and (:kind is null or t.kind = :kind)
              and (:city is null or g.city = :city)
              and (:district is null or g.district = :district)
              and (:minPrice is null or t.price >= :minPrice)
              and (:maxPrice is null or t.price <= :maxPrice)
              and (:keyword is null
                   or lower(t.name) like lower(concat('%', :keyword, '%'))
                   or lower(g.gymName) like lower(concat('%', :keyword, '%')))
            """)
    Page<TicketType> searchPublic(@Param("kind") TicketKind kind,
                                  @Param("keyword") String keyword,
                                  @Param("city") String city,
                                  @Param("district") String district,
                                  @Param("minPrice") BigDecimal minPrice,
                                  @Param("maxPrice") BigDecimal maxPrice,
                                  Pageable pageable);

    String OPEN_GROUP = """
            c.state = com.fitmatch.entity.GroupClass.State.OPEN
            and (c.classDate > :date or (c.classDate = :date and c.startTime > :time))
            and (c.classDate > :cutoffDate or (c.classDate = :cutoffDate and c.startTime > :cutoffTime)
                or (select count(s) from TrainingSession s where s.groupClass = c and s.status in :roster) >= c.minParticipants)
            and branch.active = true and pt.active = true
            and pt.status = com.fitmatch.common.enums.PtStatus.ACTIVE
            and exists (select 1 from PtAssignment a where a.ptProfile = pt and a.gymBranch = branch)
            """;

    String MARKETPLACE_CATALOG_MATCHES = """
            from TicketType t
            join t.gymProfile g
            left join GroupClass c on c.ticketType = t
            left join c.gymBranch branch
            left join c.ptProfile pt
            where g.active = true
              and g.verificationStatus = com.fitmatch.common.enums.VerificationStatus.APPROVED
              and (
                (:includeTickets = true and c.id is null and t.active = true
                 and t.status = com.fitmatch.common.enums.CatalogStatus.PUBLISHED
                 and (:ticketKind is null or t.kind = :ticketKind)
                 and (:branchId is null or exists (
                       select 1 from TicketTypeBranch link where link.ticketType = t
                         and link.gymBranch.id = :branchId and link.gymBranch.active = true)))
                or
                (:includeGroups = true and (:branchId is null or branch.id = :branchId)
                 and
            """ + OPEN_GROUP + """
                )
              )
              and (:city is null or g.city = :city)
              and (:district is null or g.district = :district)
              and (:minPrice is null or coalesce(c.seatPrice, t.price) >= :minPrice)
              and (:maxPrice is null or coalesce(c.seatPrice, t.price) <= :maxPrice)
              and (:keyword is null
                   or lower(coalesce(c.className, t.name)) like lower(concat('%', :keyword, '%'))
                   or lower(g.gymName) like lower(concat('%', :keyword, '%')))
            """;

    @Query(value = """
            select t as ticketType, c as groupClass, coalesce(c.seatPrice, t.price) as catalogPrice
            """ + MARKETPLACE_CATALOG_MATCHES,
            countQuery = "select count(t) " + MARKETPLACE_CATALOG_MATCHES)
    Page<CatalogEntry> searchMarketplaceCatalog(boolean includeTickets, boolean includeGroups, TicketKind ticketKind,
            String keyword, String city, String district, Long branchId, BigDecimal minPrice, BigDecimal maxPrice,
            LocalDate date, LocalTime time, LocalDate cutoffDate, LocalTime cutoffTime,
            List<SessionStatus> roster, Pageable pageable);

    @Query("""
            select distinct branch.id as id, branch.name as name, g.gymName as gymName
            from GroupClass c
            join c.gymBranch branch
            join branch.gymProfile g
            join c.ptProfile pt
            where g.active = true
              and g.verificationStatus = com.fitmatch.common.enums.VerificationStatus.APPROVED
              and (:city is null or g.city = :city)
              and (:district is null or g.district = :district)
              and
            """ + OPEN_GROUP + """
            order by g.gymName, branch.name, branch.id
            """)
    List<CatalogBranch> listGroupCatalogBranches(String city, String district, LocalDate date, LocalTime time,
            LocalDate cutoffDate, LocalTime cutoffTime, List<SessionStatus> roster);

    interface CatalogEntry {
        TicketType getTicketType();
        GroupClass getGroupClass();
    }

    interface CatalogBranch {
        Long getId();
        String getName();
        String getGymName();
    }
}
