package com.fitmatch.repository;

import com.fitmatch.entity.GymFacility;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface GymFacilityRepository extends JpaRepository<GymFacility, Long> {

    List<GymFacility> findByGymProfile_Id(Long gymProfileId);

    /** Bản công khai: gym tắt một hạng mục là khách không còn thấy nó nữa. */
    @org.springframework.data.jpa.repository.Query("""
            select f from GymFacility f left join f.gymBranch b
            where f.gymProfile.id = :gymProfileId and f.active = true
                and (b.id is null or b.active = true)
            order by f.id
            """)
    List<GymFacility> findByGymProfile_IdAndActiveTrueOrderByIdAsc(
            @org.springframework.data.repository.query.Param("gymProfileId") Long gymProfileId);

    /** Vừa định vị vừa kiểm tra quyền sở hữu theo user (chống IDOR). */
    Optional<GymFacility> findByIdAndGymProfile_User_Username(Long id, String username);
}
