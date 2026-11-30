package com.fitmatch.service.impl;

import com.fitmatch.common.AuditActions;
import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.PtStatus;
import com.fitmatch.common.enums.Role;
import com.fitmatch.common.enums.UserStatus;
import com.fitmatch.common.response.PageResponse;
import com.fitmatch.config.TimeZoneConfig;
import com.fitmatch.dto.pt.CreateGymPtRequest;
import com.fitmatch.dto.pt.GymPtResponse;
import com.fitmatch.dto.pt.UpdateGymPtRequest;
import com.fitmatch.entity.GymProfile;
import com.fitmatch.entity.PtProfile;
import com.fitmatch.entity.User;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.repository.PtProfileRepository;
import com.fitmatch.repository.UserRepository;
import com.fitmatch.service.AuditService;
import com.fitmatch.service.GymPtManagementService;
import com.fitmatch.service.PtShiftRosterService;
import com.fitmatch.service.support.EmailVerificationIssuer;
import com.fitmatch.service.support.GymProfileResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class GymPtManagementServiceImpl implements GymPtManagementService {

    private static final int MIN_TRAINER_AGE = 18;

    private final PtProfileRepository ptProfileRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final GymProfileResolver gymProfileResolver;
    private final AuditService auditService;
    private final com.fitmatch.repository.TrainingSessionRepository trainingSessionRepository;
    private final com.fitmatch.repository.GroupClassRepository groupClassRepository;
    private final jakarta.persistence.EntityManager entityManager;
    private final com.fitmatch.repository.GymBranchRepository gymBranchRepository;
    private final com.fitmatch.repository.PtAssignmentRepository ptAssignmentRepository;
    private final com.fitmatch.service.support.RatingAggregator ratingAggregator;
    private final com.fitmatch.repository.DisputeRepository disputeRepository;
    private final com.fitmatch.repository.IssueReportRepository issueReportRepository;
    private final com.fitmatch.repository.SessionPtCancellationRepository ptCancellationRepository;
    private final PtShiftRosterService ptShiftRosterService;
    private final com.fitmatch.service.support.PtAvatarResolver ptAvatarResolver;
    private final EmailVerificationIssuer emailVerificationIssuer;
    private final com.fitmatch.repository.VerificationTokenRepository verificationTokenRepository;

    /**
     * Mọi phản hồi PT đều đi qua đây để bảng PT của gym không có ô ảnh trống, và
     * để mọi màn hình đều biết PT đang phụ trách chi nhánh nào.
     */
    private GymPtResponse withAvatar(PtProfile profile) {
        GymPtResponse response = GymPtResponse.of(profile);
        response.setAvatarUrl(ptAvatarResolver.urlOf(profile.getId()));
        response.setBranches(branchesByPt(List.of(profile.getId()))
                .getOrDefault(profile.getId(), List.of()));
        return response;
    }

    /**
     * Chi nhánh của từng PT, nạp theo LÔ. Bảng PT của gym là màn hình gym mở
     * nhiều nhất — hỏi phân công cho từng dòng là N+1 ngay tại đó.
     */
    private Map<Long, List<GymPtResponse.BranchRef>> branchesByPt(Collection<Long> ptIds) {
        if (ptIds.isEmpty()) {
            return Map.of();
        }
        return ptAssignmentRepository.findByPtProfileIds(ptIds).stream()
                .collect(Collectors.groupingBy(a -> a.getPtProfile().getId(),
                        Collectors.mapping(a -> GymPtResponse.BranchRef.builder()
                                .id(a.getGymBranch().getId())
                                .name(a.getGymBranch().getName())
                                .active(a.getGymBranch().isActive())
                                .build(), Collectors.toList())));
    }

    @Override
    @Transactional
    public GymPtResponse createPt(String gymUsername, CreateGymPtRequest request) {
        GymProfile gym = gymProfileResolver.requireApprovedGym(gymUsername);
        validateExperience(request.getBirthDate(), request.getExperienceYears());

        if (userRepository.existsByUsername(request.getUsername())) {
            throw new BusinessException(ErrorCode.USERNAME_EXISTS,
                    "Username '" + request.getUsername() + "' is already taken");
        }
        if (userRepository.existsByEmail(request.getEmail())) {
            throw new BusinessException(ErrorCode.EMAIL_EXISTS,
                    "Email '" + request.getEmail() + "' is already registered");
        }

        // UC-019: Gym tạo tài khoản PT — ROLE_PT ngay từ đầu, không qua platform verification.
        User ptUser = userRepository.save(User.builder()
                .username(request.getUsername())
                .email(request.getEmail())
                .passwordHash(passwordEncoder.encode(request.getPassword()))
                .phone(request.getPhone())
                .role(Role.ROLE_PT)
                .status(UserStatus.ACTIVE)
                .emailVerified(false)
                .build());

        PtProfile profile = ptProfileRepository.save(PtProfile.builder()
                .user(ptUser)
                .gymProfile(gym)
                .displayName(request.getDisplayName().strip())
                .bio(request.getBio())
                .specialization(request.getSpecialization())
                .serviceArea(request.getServiceArea())
                .experienceYears(request.getExperienceYears())
                .birthDate(request.getBirthDate())
                .status(PtStatus.ACTIVE)
                .active(true)
                .build());

        // UC-019/022: gán chi nhánh ngay trong cùng transaction — PT không bao giờ
        // tồn tại ở trạng thái "chưa thuộc chi nhánh nào". Chi nhánh phải thuộc
        // chính Gym này và đang hoạt động (cùng luật với PtAssignmentServiceImpl).
        for (Long branchId : request.getBranchIds().stream().distinct().toList()) {
            var branch = gymBranchRepository.findByIdAndGymProfile_User_Username(branchId, gymUsername)
                    .orElseThrow(() -> new ResourceNotFoundException("Gym branch", branchId));
            if (!branch.isActive()) {
                throw new BusinessException(ErrorCode.INVALID_STATE,
                        "Cannot assign PT to a deactivated branch: " + branch.getName());
            }
            ptAssignmentRepository.save(com.fitmatch.entity.PtAssignment.builder()
                    .ptProfile(profile).gymBranch(branch).active(true).build());
        }

        auditService.record(AuditActions.PT_CREATED_BY_GYM, "PtProfile", profile.getId(),
                "PT " + ptUser.getUsername() + " created by gym " + gymUsername);
        emailVerificationIssuer.issue(ptUser);
        log.info("PT {} created under gym {} (profile {})", ptUser.getUsername(), gymUsername, profile.getId());
        return withAvatar(profile);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<GymPtResponse> list(String gymUsername, Long branchId, Pageable pageable) {
        GymProfile gym = gymProfileResolver.requireApprovedGym(gymUsername);
        Page<PtProfile> page = pageOfPts(gymUsername, gym, branchId, pageable);

        List<Long> ptIds = page.getContent().stream().map(PtProfile::getId).toList();
        var avatars = ptAvatarResolver.urlsOf(ptIds);
        var branches = branchesByPt(ptIds);
        return PageResponse.of(page, p -> {
            GymPtResponse response = GymPtResponse.of(p);
            response.setAvatarUrl(avatars.get(p.getId()));
            response.setBranches(branches.getOrDefault(p.getId(), List.of()));
            return response;
        });
    }

    /**
     * Trang PT, có hoặc không có bộ lọc chi nhánh.
     *
     * <p>Chi nhánh phải thuộc CHÍNH gym đang đăng nhập: id của gym khác lọt vào
     * đây sẽ là một đường đọc phân công của người ta, nên 404 chứ không im lặng
     * trả rỗng. Chi nhánh có thật mà chưa xếp PT nào thì trả trang rỗng — không
     * đẩy một danh sách id rỗng vào {@code in ()}.
     */
    private Page<PtProfile> pageOfPts(String gymUsername, GymProfile gym, Long branchId,
                                      Pageable pageable) {
        if (branchId == null) {
            return ptProfileRepository.findByGymProfile_Id(gym.getId(), pageable);
        }
        gymBranchRepository.findByIdAndGymProfile_User_Username(branchId, gymUsername)
                .orElseThrow(() -> new ResourceNotFoundException("Gym branch", branchId));
        List<Long> ptIds = ptAssignmentRepository.findPtIdsByBranchId(branchId);
        if (ptIds.isEmpty()) {
            return Page.empty(pageable);
        }
        return ptProfileRepository.findByGymProfile_IdAndIdIn(gym.getId(), ptIds, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public GymPtResponse detail(String gymUsername, Long ptId) {
        return withAvatar(requireOwnedPt(gymUsername, ptId));
    }

    @Override
    @Transactional
    public GymPtResponse update(String gymUsername, Long ptId, UpdateGymPtRequest request) {
        PtProfile profile = requireOwnedPt(gymUsername, ptId);
        User user = profile.getUser();
        String phone = request.getPhone() != null ? request.getPhone() : user.getPhone();
        if (phone == null || phone.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Số điện thoại huấn luyện viên là bắt buộc.");
        }
        if (request.isClearExperienceYears() && request.getExperienceYears() != null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Không thể vừa nhập vừa xóa số năm kinh nghiệm.");
        }
        if (request.getBirthDate() != null || request.getExperienceYears() != null) {
            LocalDate birthDate = request.getBirthDate() != null ? request.getBirthDate() : profile.getBirthDate();
            Integer years = request.getExperienceYears() != null ? request.getExperienceYears() : profile.getExperienceYears();
            validateExperience(birthDate, request.isClearExperienceYears() ? null : years);
        }
        if (request.getDisplayName() != null) {
            if (request.getDisplayName().isBlank()) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Tên hiển thị của huấn luyện viên là bắt buộc.");
            }
            profile.setDisplayName(request.getDisplayName().strip());
        }
        if (request.getBio() != null) {
            profile.setBio(request.getBio());
        }
        if (request.getSpecialization() != null) {
            profile.setSpecialization(request.getSpecialization());
        }
        if (request.getServiceArea() != null) {
            profile.setServiceArea(request.getServiceArea());
        }
        if (request.getBirthDate() != null) {
            profile.setBirthDate(request.getBirthDate());
        }
        if (request.getExperienceYears() != null || request.isClearExperienceYears()) {
            profile.setExperienceYears(request.getExperienceYears());
        }
        String nextEmail = request.getEmail() == null ? null
                : request.getEmail().strip().toLowerCase(java.util.Locale.ROOT);
        boolean emailChanged = nextEmail != null && !nextEmail.equalsIgnoreCase(user.getEmail());
        if (emailChanged) {
            if (userRepository.existsByEmailAndIdNot(nextEmail, user.getId())) {
                throw new BusinessException(ErrorCode.EMAIL_EXISTS, "Email này đã được sử dụng");
            }
            verificationTokenRepository.invalidateExisting(user, com.fitmatch.common.enums.TokenType.PASSWORD_RESET);
            user.setEmail(nextEmail);
            user.setEmailVerified(false);
            user.setTokenVersion(user.getTokenVersion() + 1);
        }
        if (request.getPhone() != null) {
            user.setPhone(phone.strip());
        }
        if (emailChanged || request.getPhone() != null) {
            userRepository.save(user);
        }
        if (emailChanged) {
            emailVerificationIssuer.issue(user);
        }
        ptProfileRepository.save(profile);
        log.info("PT profile {} updated by gym {}", ptId, gymUsername);
        return withAvatar(profile);
    }

    private static void validateExperience(LocalDate birthDate, Integer years) {
        if (years != null && years < 1) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Số năm kinh nghiệm phải từ 1 trở lên.");
        }
        if (birthDate == null) {
            if (years != null) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Cần nhập ngày sinh để xác định số năm kinh nghiệm tối đa.");
            }
            return;
        }
        if (birthDate.getYear() < 1900) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Ngày sinh của huấn luyện viên không hợp lệ.");
        }

        LocalDate today = LocalDate.now(ZoneId.of(TimeZoneConfig.APP_ZONE));
        int maxExperience = Period.between(birthDate, today).getYears() - MIN_TRAINER_AGE;
        if (maxExperience < 0) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Huấn luyện viên phải từ đủ 18 tuổi.");
        }
        if (years != null && years > maxExperience) {
            String message = maxExperience == 0
                    ? "Huấn luyện viên chưa đủ 19 tuổi chưa thể khai 1 năm kinh nghiệm."
                    : "Số năm kinh nghiệm tối đa là " + maxExperience + " năm, tính theo tuổi của huấn luyện viên.";
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, message);
        }
    }

    @Override
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public GymPtResponse updateStatus(String gymUsername, Long ptId, PtStatus status) {
        PtProfile profile = requireOwnedPt(gymUsername, ptId);
        entityManager.refresh(profile, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (status == PtStatus.SUSPENDED) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "Suspension is an admin action; gyms can only set ACTIVE or INACTIVE");
        }
        if (profile.getStatus() == PtStatus.SUSPENDED) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "PT is suspended by platform admin; only an admin can lift the suspension");
        }
        // P1-16: không cho tắt PT khi còn buổi tập tương lai — khách đã chọn PT
        // này cho ngày cụ thể, phải để họ đổi PT trước.
        if (status == PtStatus.INACTIVE) {
            var now = java.time.LocalDateTime.now(ZoneId.of(TimeZoneConfig.APP_ZONE));
            if (groupClassRepository.hasUnfinishedClasses(ptId, null, now.toLocalDate(), now.toLocalTime())) {
                throw new BusinessException(ErrorCode.INVALID_STATE,
                        "Không thể tắt PT khi còn lớp nhóm. Hãy xử lý lớp trước.");
            }
            long future = trainingSessionRepository
                    .countByPtProfile_IdAndGroupClassIsNullAndStatusAndSessionDateGreaterThanEqual(
                            ptId, com.fitmatch.common.enums.SessionStatus.SCHEDULED, now.toLocalDate());
            if (future > 0) {
                throw new BusinessException(ErrorCode.INVALID_STATE,
                        "Không thể tắt PT: còn " + future + " buổi tập đã đặt. "
                                + "Hãy để khách đổi PT trước.");
            }
        }
        profile.setStatus(status);
        profile.setActive(status == PtStatus.ACTIVE);
        ptProfileRepository.save(profile);

        // Edge case §7.4 (V85): PT tắt thì ca tương lai phải ngừng sinh slot,
        // nếu không khách vẫn thấy PT trong lưới rồi mới nhận lỗi lúc submit.
        // Tắt MỀM để khi Gym bật lại PT thì lịch cũ còn đó mà xếp lại có chủ đích.
        if (status != PtStatus.ACTIVE) {
            int deactivated = ptShiftRosterService.deactivateFutureShifts(ptId);
            if (deactivated > 0) {
                log.info("PT {} deactivated -> {} future shift row(s) disabled", ptId, deactivated);
            }
        }

        auditService.record(AuditActions.PT_STATUS_CHANGE, "PtProfile", ptId,
                "Status set to " + status + " by gym " + gymUsername);
        log.info("PT {} status set to {} by gym {}", ptId, status, gymUsername);
        return withAvatar(profile);
    }

    @Override
    @Transactional(readOnly = true)
    public com.fitmatch.dto.pt.PtPerformanceResponse getPerformance(String gymUsername, Long ptId) {
        PtProfile pt = requireOwnedPt(gymUsername, ptId);
        return performance(pt);
    }

    @Transactional(readOnly = true)
    public com.fitmatch.dto.pt.PtPerformanceResponse myPerformance(String username) {
        PtProfile pt = ptProfileRepository.findByUser_Username(username)
                .orElseThrow(() -> new ResourceNotFoundException("PT profile", username));
        return performance(pt);
    }

    private com.fitmatch.dto.pt.PtPerformanceResponse performance(PtProfile pt) {
        Long ptId = pt.getId();
        var rating = ratingAggregator.forPt(ptId);
        long completed = trainingSessionRepository.countByPtProfile_IdAndStatus(ptId,
                com.fitmatch.common.enums.SessionStatus.DONE);
        long cancelled = trainingSessionRepository.countByPtProfile_IdAndStatusIn(ptId, java.util.List.of(
                com.fitmatch.common.enums.SessionStatus.CANCELLED,
                com.fitmatch.common.enums.SessionStatus.CANCELLED_BY_GYM,
                com.fitmatch.common.enums.SessionStatus.CANCELLED_BY_CUSTOMER))
                + ptCancellationRepository.countByFormerPtProfile_Id(ptId);
        long noShows = trainingSessionRepository.countByPtProfile_IdAndPtAttendanceStatus(ptId,
                com.fitmatch.common.enums.AttendanceStatus.ABSENT);
        long attendanceTotal = trainingSessionRepository.countPastPtAttendance(ptId);
        return new com.fitmatch.dto.pt.PtPerformanceResponse(ptId, pt.getDisplayName(),
                rating.average(), rating.count(), completed, cancelled, noShows,
                disputeRepository.countBySession_PtProfile_Id(ptId),
                issueReportRepository.countIncidentsForPt(ptId),
                rate(cancelled, cancelled + completed), rate(noShows, attendanceTotal));
    }

    private java.math.BigDecimal rate(long count, long total) {
        if (total == 0) return null;
        return java.math.BigDecimal.valueOf(count)
                .divide(java.math.BigDecimal.valueOf(total), 4, java.math.RoundingMode.HALF_UP);
    }

    /** PT phải thuộc Gym của operator đang đăng nhập (chống IDOR) và Gym phải còn APPROVED. */
    PtProfile requireOwnedPt(String gymUsername, Long ptId) {
        PtProfile pt = ptProfileRepository.findByIdAndGymProfile_User_Username(ptId, gymUsername)
                .orElseThrow(() -> new ResourceNotFoundException("PT profile", ptId));
        // P1-1.2: Gym bị đình chỉ (SUSPENDED) / chưa duyệt không được quản lý PT. null-safe:
        // prod luôn có gymProfile (FK optional=false), null chỉ xảy ra trong mock test.
        if (pt.getGymProfile() != null
                && pt.getGymProfile().getVerificationStatus() != com.fitmatch.common.enums.VerificationStatus.APPROVED) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "Gym must be APPROVED to manage its trainers (current: "
                            + pt.getGymProfile().getVerificationStatus() + ")");
        }
        return pt;
    }
}
