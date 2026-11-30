package com.fitmatch.repository;

import com.fitmatch.common.enums.IssueTargetType;
import com.fitmatch.common.enums.ReportStatus;
import com.fitmatch.entity.IssueReport;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface IssueReportRepository extends JpaRepository<IssueReport, Long> {

    /** Chống spam: mỗi người một report đang mở cho mỗi đối tượng. */
    boolean existsByCreatedByAndTargetTypeAndTargetIdAndStatus(
            String createdBy, IssueTargetType targetType, Long targetId, ReportStatus status);

    Page<IssueReport> findByCreatedBy(String createdBy, Pageable pageable);

    Page<IssueReport> findByStatus(ReportStatus status, Pageable pageable);

    /** V94: số báo cáo vấn đề còn mở — nguồn của chấm đỏ trên menu admin. */
    long countByStatus(ReportStatus status);

    @org.springframework.data.jpa.repository.Query("""
            select count(r) from IssueReport r where
                (r.targetType = com.fitmatch.common.enums.IssueTargetType.PT and r.targetId = :ptId)
                or (r.targetType = com.fitmatch.common.enums.IssueTargetType.BOOKING and r.targetId in
                    (select s.ticket.id from TrainingSession s where s.ptProfile.id = :ptId))
            """)
    long countIncidentsForPt(@org.springframework.data.repository.query.Param("ptId") Long ptId);
}
