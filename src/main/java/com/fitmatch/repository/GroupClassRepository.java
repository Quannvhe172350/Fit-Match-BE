package com.fitmatch.repository;

import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.entity.GroupClass;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

public interface GroupClassRepository extends JpaRepository<GroupClass, Long> {
    @Query("""
            select count(g) > 0 from GroupClass g
            where (:ptId is null or g.ptProfile.id = :ptId)
              and (:branchId is null or g.gymBranch.id = :branchId)
              and g.state <> com.fitmatch.entity.GroupClass.State.CANCELLED
              and (g.classDate > :date or (g.classDate = :date and g.endTime > :time))
            """)
    boolean hasUnfinishedClasses(Long ptId, Long branchId, LocalDate date, LocalTime time);

    @Query("""
            select g.id from GroupClass g
            where g.startCheckedAt is null and g.state <> :cancelled
              and (g.classDate < :cutoffDate or (g.classDate = :cutoffDate and g.startTime <= :cutoffTime))
              and ((g.classDate < :date or (g.classDate = :date and g.startTime <= :time))
                or (select count(s) from TrainingSession s where s.groupClass = g and s.status in :roster) < g.minParticipants)
            order by g.classDate, g.startTime, g.id
            """)
    List<Long> findClassesDueForEvaluation(LocalDate date, LocalTime time, LocalDate cutoffDate, LocalTime cutoffTime,
            GroupClass.State cancelled, List<SessionStatus> roster);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from GroupClass g where g.id = :id")
    Optional<GroupClass> lockById(Long id);

    List<GroupClass> findByGymBranch_GymProfile_IdAndClassDateGreaterThanEqualOrderByClassDateAscStartTimeAsc(
            Long gymId, LocalDate from);

    List<GroupClass> findByGymBranch_GymProfile_User_UsernameAndClassDateBetweenOrderByClassDateAscStartTimeAsc(
            String username, LocalDate from, LocalDate to);

    List<GroupClass> findByGymBranch_GymProfile_User_UsernameOrderByClassDateDescStartTimeAsc(String username);

    List<GroupClass> findByPtProfile_User_UsernameAndClassDateBetweenAndStateNotOrderByClassDateAscStartTimeAsc(
            String username, LocalDate from, LocalDate to, GroupClass.State state);

}
