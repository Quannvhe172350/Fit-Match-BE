package com.fitmatch.repository;

import com.fitmatch.common.enums.VerificationStatus;
import com.fitmatch.entity.PtCertification;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PtCertificationRepository extends JpaRepository<PtCertification, Long> {

    List<PtCertification> findByPtProfile_Id(Long ptProfileId);

    @EntityGraph(attributePaths = "ptProfile")
    Page<PtCertification> findByPtProfile_GymProfile_IdAndReviewStatusOrderByIdDesc(
            Long gymId, VerificationStatus reviewStatus, Pageable pageable);

    /** Dùng để vừa định vị chứng chỉ vừa kiểm tra quyền sở hữu theo user. */
    Optional<PtCertification> findByIdAndPtProfile_User_Username(Long id, String username);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PtCertification> findForUpdateByIdAndPtProfile_User_Username(Long id, String username);

    /** UC-020: định vị chứng chỉ trong phạm vi một PT (Gym quản lý). */
    Optional<PtCertification> findByIdAndPtProfile_Id(Long id, Long ptProfileId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PtCertification> findForUpdateByIdAndPtProfile_Id(Long id, Long ptProfileId);
}
