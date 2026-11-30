package com.fitmatch.service;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.SessionStatus;
import com.fitmatch.dto.gym.BranchRequest;
import com.fitmatch.dto.gym.BranchResponse;
import com.fitmatch.dto.gym.FacilityResponse;
import com.fitmatch.entity.GymFacility;
import com.fitmatch.entity.GymBranch;
import com.fitmatch.entity.GymProfile;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.repository.GymBranchRepository;
import com.fitmatch.repository.TrainingSessionRepository;
import com.fitmatch.service.impl.GymBranchServiceImpl;
import com.fitmatch.service.support.GymProfileResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GymBranchServiceImplTest {

    @Mock private GymBranchRepository branchRepository;
    @Mock private GymProfileResolver gymProfileResolver;
    @Mock private TrainingSessionRepository trainingSessionRepository;
    @Mock private com.fitmatch.repository.OperatingHourRepository operatingHourRepository;
    // UC-18 (V55): geocode fail-soft — mock trả null/none nên chi nhánh vẫn lưu bình thường.
    @Mock private com.fitmatch.service.support.AddressGeocoder addressGeocoder;
    @Mock private com.fitmatch.repository.GroupClassRepository groupClassRepository;
    @InjectMocks private GymBranchServiceImpl service;

    @org.junit.jupiter.api.BeforeEach
    void geocoderReturnsNothing() {
        org.mockito.Mockito.lenient()
                .when(addressGeocoder.resolve(any(), any(), any(), any()))
                .thenReturn(com.fitmatch.service.support.AddressGeocoder.Resolution.none());
    }

    @Test
    void create_persistsActiveBranch() {
        when(gymProfileResolver.requireApprovedGym("ops")).thenReturn(GymProfile.builder().id(3L).build());
        when(branchRepository.save(any(GymBranch.class))).thenAnswer(inv -> {
            GymBranch b = inv.getArgument(0);
            b.setId(1L);
            return b;
        });

        BranchResponse res = service.create("ops", BranchRequest.builder().name("District 1").build());

        assertThat(res.getName()).isEqualTo("District 1");
        assertThat(res.isActive()).isTrue();
        // UC-017/UC-030: chi nhánh mới được seed giờ hoạt động mặc định cả tuần.
        org.mockito.Mockito.verify(operatingHourRepository).saveAll(org.mockito.ArgumentMatchers.argThat(hours ->
                ((java.util.Collection<?>) hours).size() == 7));
    }

    @Test
    void detail_notOwned_throws() {
        when(branchRepository.findByIdAndGymProfile_User_Username(9L, "ops")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.detail("ops", 9L)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void reactivationRestoresOnlyFacilitiesStillEnabled() {
        GymBranch closed = GymBranch.builder().id(9L).active(false).build();
        GymFacility enabled = GymFacility.builder().gymBranch(closed).active(true).build();
        GymFacility disabled = GymFacility.builder().gymBranch(closed).active(false).build();
        when(branchRepository.findByIdAndGymProfile_User_Username(9L, "ops")).thenReturn(Optional.of(closed));
        when(branchRepository.save(closed)).thenReturn(closed);

        assertThat(FacilityResponse.of(enabled).isActive()).isFalse();
        assertThat(service.reactivate("ops", 9L).isActive()).isTrue();
        assertThat(FacilityResponse.of(enabled).isActive()).isTrue();
        assertThat(FacilityResponse.of(disabled).isActive()).isFalse();
    }

    @Test
    void reactivationRequiresOwnership() {
        when(branchRepository.findByIdAndGymProfile_User_Username(9L, "other")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.reactivate("other", 9L)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void capacityRejectsFractionalAndOverflowingJsonNumbers() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        assertThat(mapper.readValue("{\"capacity\":17}", BranchRequest.class).getCapacity()).isEqualTo(17);
        assertThatThrownBy(() -> mapper.readValue("{\"capacity\":1.5}", BranchRequest.class))
                .isInstanceOf(com.fasterxml.jackson.databind.JsonMappingException.class);
        assertThatThrownBy(() -> mapper.readValue("{\"capacity\":2147483648}", BranchRequest.class))
                .isInstanceOf(com.fasterxml.jackson.databind.JsonMappingException.class);
    }

    // ----- UC-18 (V55): geocoding khi sửa chi nhánh -----

    private GymBranch geocodedBranch() {
        return GymBranch.builder()
                .id(4L).name("Hoan Kiem").address("1 Dinh Tien Hoang").city("Ha Noi").district("Hoan Kiem")
                .latitude(new java.math.BigDecimal("21.0290")).longitude(new java.math.BigDecimal("105.8526"))
                .build();
    }

    /** Sửa số điện thoại mà địa chỉ không đổi thì KHÔNG được đốt thêm một lượt gọi Google. */
    @Test
    void update_addressUnchanged_doesNotReGeocode() {
        when(branchRepository.findByIdAndGymProfile_User_Username(4L, "ops"))
                .thenReturn(Optional.of(geocodedBranch()));
        when(branchRepository.save(any(GymBranch.class))).thenAnswer(inv -> inv.getArgument(0));

        service.update("ops", 4L, BranchRequest.builder()
                .name("Hoan Kiem").address("1 Dinh Tien Hoang").city("Ha Noi").district("Hoan Kiem")
                .phone("0909000111").build());

        org.mockito.Mockito.verify(addressGeocoder, org.mockito.Mockito.never())
                .resolve(any(), any(), any(), any());
    }

    @Test
    void update_addressChanged_reGeocodes() {
        when(branchRepository.findByIdAndGymProfile_User_Username(4L, "ops"))
                .thenReturn(Optional.of(geocodedBranch()));
        when(branchRepository.save(any(GymBranch.class))).thenAnswer(inv -> inv.getArgument(0));

        service.update("ops", 4L, BranchRequest.builder()
                .name("Hoan Kiem").address("2 Le Thai To").city("Ha Noi").district("Hoan Kiem").build());

        org.mockito.Mockito.verify(addressGeocoder).resolve(any(), any(), any(), any());
    }

    /** Chi nhánh chưa có toạ độ phải được thử lại, kể cả khi địa chỉ giữ nguyên. */
    @Test
    void update_missingCoordinates_retriesGeocoding() {
        GymBranch branch = geocodedBranch();
        branch.setLatitude(null);
        branch.setLongitude(null);
        when(branchRepository.findByIdAndGymProfile_User_Username(4L, "ops")).thenReturn(Optional.of(branch));
        when(branchRepository.save(any(GymBranch.class))).thenAnswer(inv -> inv.getArgument(0));

        service.update("ops", 4L, BranchRequest.builder()
                .name("Hoan Kiem").address("1 Dinh Tien Hoang").city("Ha Noi").district("Hoan Kiem").build());

        org.mockito.Mockito.verify(addressGeocoder).resolve(any(), any(), any(), any());
    }

    /** Geocode hỏng KHÔNG được xoá trắng toạ độ đang có. */
    @Test
    void update_geocodingFails_keepsExistingCoordinates() {
        when(branchRepository.findByIdAndGymProfile_User_Username(4L, "ops"))
                .thenReturn(Optional.of(geocodedBranch()));
        when(branchRepository.save(any(GymBranch.class))).thenAnswer(inv -> inv.getArgument(0));

        BranchResponse res = service.update("ops", 4L, BranchRequest.builder()
                .name("Hoan Kiem").address("2 Le Thai To").city("Ha Noi").district("Hoan Kiem").build());

        assertThat(res.getLatitude()).isEqualByComparingTo("21.0290");
        assertThat(res.getLongitude()).isEqualByComparingTo("105.8526");
    }

    @Test
    void deactivate_blockedByScheduledSessions() {
        GymBranch branch = GymBranch.builder().id(9L).active(true).build();
        when(branchRepository.findByIdAndGymProfile_User_Username(9L, "ops")).thenReturn(Optional.of(branch));
        when(branchRepository.lockById(9L)).thenReturn(Optional.of(branch));
        when(trainingSessionRepository
                .countByGymBranch_IdAndGroupClassIsNullAndStatusAndSessionDateGreaterThanEqual(
                        eq(9L), eq(SessionStatus.SCHEDULED), any()))
                .thenReturn(2L);

        assertThatThrownBy(() -> service.deactivate("ops", 9L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
        assertThat(branch.isActive()).isTrue();
        verify(branchRepository, never()).save(any());
    }

    @Test
    void deactivate_blockedByUnfinishedGroupClass() {
        GymBranch branch = GymBranch.builder().id(9L).active(true).build();
        when(branchRepository.findByIdAndGymProfile_User_Username(9L, "ops")).thenReturn(Optional.of(branch));
        when(branchRepository.lockById(9L)).thenReturn(Optional.of(branch));
        when(trainingSessionRepository
                .countByGymBranch_IdAndGroupClassIsNullAndStatusAndSessionDateGreaterThanEqual(
                        eq(9L), eq(SessionStatus.SCHEDULED), any()))
                .thenReturn(0L);
        when(groupClassRepository.hasUnfinishedClasses(isNull(), eq(9L), any(), any())).thenReturn(true);

        assertThatThrownBy(() -> service.deactivate("ops", 9L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("lớp nhóm");
        assertThat(branch.isActive()).isTrue();
        verify(branchRepository, never()).save(any());
    }

    @Test
    void deactivate_allowedWhenClassesAlreadyEndedAndNoScheduledSessions() {
        GymBranch branch = GymBranch.builder().id(9L).active(true).build();
        when(branchRepository.findByIdAndGymProfile_User_Username(9L, "ops")).thenReturn(Optional.of(branch));
        when(branchRepository.lockById(9L)).thenReturn(Optional.of(branch));
        when(trainingSessionRepository
                .countByGymBranch_IdAndGroupClassIsNullAndStatusAndSessionDateGreaterThanEqual(
                        eq(9L), eq(SessionStatus.SCHEDULED), any()))
                .thenReturn(0L);
        when(groupClassRepository.hasUnfinishedClasses(isNull(), eq(9L), any(), any())).thenReturn(false);

        service.deactivate("ops", 9L);

        assertThat(branch.isActive()).isFalse();
        verify(branchRepository).save(branch);
    }
}
