package com.fitmatch.service;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.PtStatus;
import com.fitmatch.common.enums.Role;
import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.dto.pt.CreateGymPtRequest;
import com.fitmatch.dto.pt.UpdateGymPtRequest;
import com.fitmatch.entity.GymBranch;
import com.fitmatch.entity.PtProfile;
import com.fitmatch.entity.User;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.repository.GymBranchRepository;
import com.fitmatch.repository.PtAssignmentRepository;
import com.fitmatch.repository.PtProfileRepository;
import com.fitmatch.repository.TrainingSessionRepository;
import com.fitmatch.repository.UserRepository;
import com.fitmatch.service.impl.GymPtManagementServiceImpl;
import com.fitmatch.service.support.EmailVerificationIssuer;
import com.fitmatch.service.support.GymProfileResolver;
import com.fitmatch.service.support.PtAvatarResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GymPtManagementServiceTest {
    @Mock private PtProfileRepository profiles;
    @Mock private UserRepository users;
    @Mock private PasswordEncoder encoder;
    @Mock private GymProfileResolver gyms;
    @Mock private AuditService audit;
    @Mock private GymBranchRepository branches;
    @Mock private PtAssignmentRepository assignments;
    @Mock private PtAvatarResolver avatars;
    @Mock private EmailVerificationIssuer verification;
    @Mock private com.fitmatch.repository.VerificationTokenRepository verificationTokens;
    @Mock private jakarta.persistence.EntityManager entityManager;
    @Mock private com.fitmatch.repository.GroupClassRepository groupClassRepository;
    @Mock private TrainingSessionRepository trainingSessionRepository;
    @Mock private PtShiftRosterService ptShiftRosterService;
    @InjectMocks private GymPtManagementServiceImpl service;

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
    }

    private PtProfile editableTrainer() {
        User account = User.builder().phone("0901234567").build();
        PtProfile profile = PtProfile.builder().id(3L).user(account).build();
        when(profiles.findByIdAndGymProfile_User_Username(3L, "gym")).thenReturn(Optional.of(profile));
        return profile;
    }

    @Test
    void changingTrainerEmailRevokesPreviousCredentialsAndRequestsVerification() {
        User user = editableTrainer().getUser();
        user.setEmail("old@example.test");
        user.setEmailVerified(true);
        user.setTokenVersion(4);

        var updated = service.update("gym", 3L,
                UpdateGymPtRequest.builder().email("NEW@example.test").build());

        assertThat(updated.getEmail()).isEqualTo("new@example.test");
        assertThat(updated.isEmailVerified()).isFalse();
        assertThat(user.getTokenVersion()).isEqualTo(5);
        verify(verificationTokens).invalidateExisting(user, com.fitmatch.common.enums.TokenType.PASSWORD_RESET);
        verify(verification).issue(user);
    }

    @Test
    void duplicateTrainerEmailIsRejectedWithoutChangingTheAccount() {
        User user = editableTrainer().getUser();
        user.setId(72L);
        user.setEmail("old@example.test");
        when(users.existsByEmailAndIdNot("taken@example.test", 72L)).thenReturn(true);

        assertThatThrownBy(() -> service.update("gym", 3L,
                UpdateGymPtRequest.builder().email("taken@example.test").build()))
                .isInstanceOf(BusinessException.class).hasMessageContaining("đã được sử dụng");
        assertThat(user.getEmail()).isEqualTo("old@example.test");
        verifyNoInteractions(verificationTokens, verification);
    }

    @Test
    void gymCreatedTrainerReceivesVerificationForAnUnverifiedAccount() {
        when(users.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(profiles.save(any(PtProfile.class))).thenAnswer(invocation -> {
            PtProfile profile = invocation.getArgument(0);
            profile.setId(3L);
            return profile;
        });
        when(branches.findByIdAndGymProfile_User_Username(1L, "gym"))
                .thenReturn(Optional.of(GymBranch.builder().active(true).build()));
        LocalDate birthDate = today().minusYears(23);
        var request = CreateGymPtRequest.builder().username("trainer").email("trainer@example.test")
                .password("Example123").displayName(" Trainer ").branchIds(List.of(1L)).birthDate(birthDate).experienceYears(5).build();

        var created = service.createPt("gym", request);

        assertThat(created.isEmailVerified()).isFalse();
        assertThat(created.getDisplayName()).isEqualTo("Trainer");
        assertThat(created.getBirthDate()).isEqualTo(birthDate);
        assertThat(created.getExperienceYears()).isEqualTo(5);
        var account = org.mockito.ArgumentCaptor.forClass(User.class);
        verify(verification).issue(account.capture());
        assertThat(account.getValue().getRole()).isEqualTo(Role.ROLE_PT);
        assertThat(account.getValue().getEmail()).isEqualTo(request.getEmail());
        assertThat(account.getValue().isEmailVerified()).isFalse();
    }

    @Test
    void legacyTrainerWithoutPhoneCannotSaveProfileUntilPhoneIsProvided() {
        User account = User.builder().build();
        PtProfile profile = PtProfile.builder().id(3L).user(account).build();
        when(profiles.findByIdAndGymProfile_User_Username(3L, "gym")).thenReturn(Optional.of(profile));

        assertThatThrownBy(() -> service.update("gym", 3L, new UpdateGymPtRequest()))
                .isInstanceOf(BusinessException.class).hasMessageContaining("bắt buộc");
        assertThatThrownBy(() -> service.update("gym", 3L, UpdateGymPtRequest.builder().phone(" ").build()))
                .isInstanceOf(BusinessException.class).hasMessageContaining("bắt buộc");
        verifyNoInteractions(users);

        var updated = service.update("gym", 3L, UpdateGymPtRequest.builder().phone("0901234567").build());
        assertThat(updated.getPhone()).isEqualTo("0901234567");
    }

    @Test
    void cannotSetExperienceWithoutKnowingTheTrainersAge() {
        PtProfile profile = editableTrainer();

        assertThatThrownBy(() -> service.update("gym", 3L, UpdateGymPtRequest.builder().experienceYears(100).build()))
                .isInstanceOf(BusinessException.class).hasMessageContaining("ngày sinh");
        assertThat(profile.getExperienceYears()).isNull();
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 6, 100})
    void rejectsExperienceOutsideTheAgeBasedRangeOnCreateAndEdit(int years) {
        PtProfile profile = editableTrainer();
        LocalDate birthDate = today().minusYears(23);
        profile.setBirthDate(birthDate);

        assertThatThrownBy(() -> service.createPt("gym", CreateGymPtRequest.builder()
                .birthDate(birthDate).experienceYears(years).build())).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.update("gym", 3L, UpdateGymPtRequest.builder()
                .experienceYears(years).build())).isInstanceOf(BusinessException.class);
        assertThat(profile.getExperienceYears()).isNull();
        verifyNoInteractions(users, verification);
    }

    @Test
    void checksCompletedYearsAndRevalidatesWhenBirthDateChanges() {
        PtProfile profile = editableTrainer();
        LocalDate dateOfLastYearsBirthday = today().minusYears(23).plusDays(1);
        var updated = service.update("gym", 3L, UpdateGymPtRequest.builder()
                .birthDate(dateOfLastYearsBirthday).experienceYears(4).build());
        assertThat(updated.getExperienceYears()).isEqualTo(4);
        assertThat(updated.getBirthDate()).isEqualTo(dateOfLastYearsBirthday);
        assertThatThrownBy(() -> service.update("gym", 3L, UpdateGymPtRequest.builder()
                .birthDate(today().minusYears(21)).build())).isInstanceOf(BusinessException.class);
        assertThat(profile.getBirthDate()).isEqualTo(dateOfLastYearsBirthday);
    }

    @Test
    void requiresAdultBirthDateAndAllowsNoExperienceAtAgeEighteen() {
        PtProfile profile = editableTrainer();
        assertThatThrownBy(() -> service.update("gym", 3L, UpdateGymPtRequest.builder()
                .birthDate(today().minusYears(18).plusDays(1)).build())).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.update("gym", 3L, UpdateGymPtRequest.builder()
                .birthDate(today().plusDays(1)).build())).isInstanceOf(BusinessException.class);
        LocalDate eighteenthBirthday = today().minusYears(18);
        assertThatThrownBy(() -> service.update("gym", 3L, UpdateGymPtRequest.builder()
                .birthDate(eighteenthBirthday).experienceYears(1).build())).isInstanceOf(BusinessException.class);
        assertThat(service.update("gym", 3L, UpdateGymPtRequest.builder().birthDate(eighteenthBirthday).build())
                .getExperienceYears()).isNull();
        assertThat(profile.getBirthDate()).isEqualTo(eighteenthBirthday);
    }

    @Test
    void legacyExperienceIsKeptOnUnrelatedEditsAndCanBeCleared() {
        PtProfile profile = editableTrainer();
        profile.setExperienceYears(100);
        assertThat(service.update("gym", 3L, UpdateGymPtRequest.builder().displayName("Trainer").build())
                .getExperienceYears()).isEqualTo(100);
        assertThat(service.update("gym", 3L, UpdateGymPtRequest.builder()
                .birthDate(today().minusYears(18)).clearExperienceYears(true).build()).getExperienceYears()).isNull();
    }

    @Test
    void clearExperienceYearsAndExperienceYears_areMutuallyExclusive() {
        PtProfile profile = editableTrainer();
        profile.setBirthDate(today().minusYears(25));
        profile.setExperienceYears(3);

        assertThatThrownBy(() -> service.update("gym", 3L, UpdateGymPtRequest.builder()
                .clearExperienceYears(true).experienceYears(2).build()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_ERROR);
        assertThat(profile.getExperienceYears()).isEqualTo(3);
        verify(profiles, never()).save(any());
    }

    @Test
    void updateStatus_inactiveBlockedByUnfinishedGroupClass() {
        PtProfile profile = editableTrainer();
        profile.setStatus(PtStatus.ACTIVE);
        profile.setActive(true);
        when(groupClassRepository.hasUnfinishedClasses(eq(3L), isNull(), any(), any())).thenReturn(true);

        assertThatThrownBy(() -> service.updateStatus("gym", 3L, PtStatus.INACTIVE))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("lớp nhóm");
        assertThat(profile.getStatus()).isEqualTo(PtStatus.ACTIVE);
        verify(profiles, never()).save(any());
    }

    @Test
    void updateStatus_inactiveBlockedByScheduledSessions() {
        PtProfile profile = editableTrainer();
        profile.setStatus(PtStatus.ACTIVE);
        profile.setActive(true);
        when(groupClassRepository.hasUnfinishedClasses(eq(3L), isNull(), any(), any())).thenReturn(false);
        when(trainingSessionRepository
                .countByPtProfile_IdAndGroupClassIsNullAndStatusAndSessionDateGreaterThanEqual(
                        eq(3L), eq(SessionStatus.SCHEDULED), any()))
                .thenReturn(1L);

        assertThatThrownBy(() -> service.updateStatus("gym", 3L, PtStatus.INACTIVE))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("buổi tập đã đặt");
        assertThat(profile.getStatus()).isEqualTo(PtStatus.ACTIVE);
        verify(profiles, never()).save(any());
    }

    @Test
    void updateStatus_inactiveAllowedWhenNoUnfinishedClassesOrScheduledSessions() {
        PtProfile profile = editableTrainer();
        profile.setStatus(PtStatus.ACTIVE);
        profile.setActive(true);
        when(groupClassRepository.hasUnfinishedClasses(eq(3L), isNull(), any(), any())).thenReturn(false);
        when(trainingSessionRepository
                .countByPtProfile_IdAndGroupClassIsNullAndStatusAndSessionDateGreaterThanEqual(
                        eq(3L), eq(SessionStatus.SCHEDULED), any()))
                .thenReturn(0L);

        var res = service.updateStatus("gym", 3L, PtStatus.INACTIVE);

        assertThat(res.getStatus()).isEqualTo(PtStatus.INACTIVE);
        assertThat(profile.isActive()).isFalse();
        verify(profiles).save(profile);
        verify(ptShiftRosterService).deactivateFutureShifts(3L);
    }
}
