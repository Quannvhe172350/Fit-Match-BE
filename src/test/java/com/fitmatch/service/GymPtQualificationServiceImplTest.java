package com.fitmatch.service;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.VerificationStatus;
import com.fitmatch.common.response.PageResponse;
import com.fitmatch.dto.pt.CertificationRequest;
import com.fitmatch.dto.pt.CertificationResponse;
import com.fitmatch.dto.pt.PendingPtCertificationResponse;
import com.fitmatch.dto.pt.PtDocumentDto;
import com.fitmatch.dto.pt.PtDocumentResponse;
import com.fitmatch.entity.GymProfile;
import com.fitmatch.entity.PtCertification;
import com.fitmatch.entity.PtDocument;
import com.fitmatch.entity.PtProfile;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.repository.PtCertificationRepository;
import com.fitmatch.repository.PtDocumentRepository;
import com.fitmatch.repository.PtProfileRepository;
import com.fitmatch.service.impl.GymPtQualificationServiceImpl;
import com.fitmatch.service.support.GymProfileResolver;
import com.fitmatch.service.support.NotificationDispatcher;
import com.fitmatch.service.support.PrivateDocumentAccess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GymPtQualificationServiceImplTest {

    @Mock private PtProfileRepository ptProfileRepository;
    @Mock private PtCertificationRepository ptCertificationRepository;
    @Mock private PtDocumentRepository ptDocumentRepository;
    @Mock private PrivateDocumentAccess privateDocuments;
    @Mock private GymProfileResolver gyms;
    @Mock private NotificationDispatcher notifications;
    @InjectMocks private GymPtQualificationServiceImpl service;

    private PtProfile ownedPt(Long ptId, VerificationStatus gymStatus) {
        GymProfile gym = GymProfile.builder().id(8L).gymName("Fit Gym").verificationStatus(gymStatus).build();
        return PtProfile.builder().id(ptId).displayName("Coach A").gymProfile(gym).build();
    }

    @Test
    void addCertification_validatesProofOwnershipAndSaves() {
        PtProfile pt = ownedPt(5L, VerificationStatus.APPROVED);
        String proof = "/api/files/documents/cert.pdf";
        when(ptProfileRepository.findByIdAndGymProfile_User_Username(5L, "gym1")).thenReturn(Optional.of(pt));
        when(privateDocuments.requireOwnedCertificationFile("gym1", proof)).thenReturn(proof);
        when(ptCertificationRepository.save(any(PtCertification.class))).thenAnswer(inv -> {
            PtCertification c = inv.getArgument(0);
            c.setId(42L);
            return c;
        });

        CertificationResponse res = service.addCertification("gym1", 5L, CertificationRequest.builder()
                .name("ACE CPT")
                .issuingOrganization("ACE")
                .issueDate(LocalDate.of(2025, 1, 10))
                .credentialUrl(proof)
                .build());

        assertThat(res.getId()).isEqualTo(42L);
        assertThat(res.getName()).isEqualTo("ACE CPT");
        assertThat(res.getCredentialUrl()).isEqualTo(proof);
    }

    @Test
    void updateCertification_onlyApprovedAllowed() {
        PtProfile pt = ownedPt(5L, VerificationStatus.APPROVED);
        PtCertification pendingCert = PtCertification.builder()
                .id(12L).ptProfile(pt).name("Old").reviewStatus(VerificationStatus.PENDING).build();

        when(ptProfileRepository.findByIdAndGymProfile_User_Username(5L, "gym1")).thenReturn(Optional.of(pt));
        when(ptCertificationRepository.findForUpdateByIdAndPtProfile_Id(12L, 5L))
                .thenReturn(Optional.of(pendingCert));

        assertThatThrownBy(() -> service.updateCertification("gym1", 5L, 12L,
                CertificationRequest.builder().name("New").build()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
        verify(ptCertificationRepository, never()).save(any());
    }

    @Test
    void updateCertification_approvedAndProofChanged_revalidatesProofOwnership() {
        PtProfile pt = ownedPt(5L, VerificationStatus.APPROVED);
        PtCertification approvedCert = PtCertification.builder()
                .id(12L).ptProfile(pt).name("Old").credentialUrl("/api/files/documents/old.pdf")
                .reviewStatus(VerificationStatus.APPROVED).build();
        String newProof = "/api/files/documents/new.pdf";

        when(ptProfileRepository.findByIdAndGymProfile_User_Username(5L, "gym1")).thenReturn(Optional.of(pt));
        when(ptCertificationRepository.findForUpdateByIdAndPtProfile_Id(12L, 5L))
                .thenReturn(Optional.of(approvedCert));
        when(privateDocuments.requireOwnedCertificationFile("gym1", newProof)).thenReturn(newProof);

        CertificationResponse res = service.updateCertification("gym1", 5L, 12L,
                CertificationRequest.builder().name("Updated").credentialUrl(newProof).build());

        assertThat(res.getName()).isEqualTo("Updated");
        assertThat(res.getCredentialUrl()).isEqualTo(newProof);
        verify(privateDocuments).requireOwnedCertificationFile("gym1", newProof);
        verify(ptCertificationRepository).save(approvedCert);
    }

    @Test
    void reviewCertification_pendingToApprovedAndRejected_updatesAndNotifies() {
        PtProfile pt = ownedPt(5L, VerificationStatus.APPROVED);
        PtCertification cert = PtCertification.builder()
                .id(12L).ptProfile(pt).name("NASM").reviewStatus(VerificationStatus.PENDING).build();

        when(ptProfileRepository.findByIdAndGymProfile_User_Username(5L, "gym1")).thenReturn(Optional.of(pt));
        when(ptCertificationRepository.findForUpdateByIdAndPtProfile_Id(12L, 5L)).thenReturn(Optional.of(cert));

        CertificationResponse res = service.reviewCertification("gym1", 5L, 12L, true);

        assertThat(res.getReviewStatus()).isEqualTo(VerificationStatus.APPROVED);
        verify(notifications).ptCertificationDecided(cert, true);
    }

    @Test
    void reviewCertification_idempotentRepeat_doesNotNotifyTwice() {
        PtProfile pt = ownedPt(5L, VerificationStatus.APPROVED);
        PtCertification cert = PtCertification.builder()
                .id(12L).ptProfile(pt).name("NASM").reviewStatus(VerificationStatus.APPROVED).build();

        when(ptProfileRepository.findByIdAndGymProfile_User_Username(5L, "gym1")).thenReturn(Optional.of(pt));
        when(ptCertificationRepository.findForUpdateByIdAndPtProfile_Id(12L, 5L)).thenReturn(Optional.of(cert));

        CertificationResponse res = service.reviewCertification("gym1", 5L, 12L, true);

        assertThat(res.getReviewStatus()).isEqualTo(VerificationStatus.APPROVED);
        verifyNoInteractions(notifications);
    }

    @Test
    void reviewCertification_conflictingNonPendingState_throwsInvalidState() {
        PtProfile pt = ownedPt(5L, VerificationStatus.APPROVED);
        PtCertification cert = PtCertification.builder()
                .id(12L).ptProfile(pt).name("NASM").reviewStatus(VerificationStatus.APPROVED).build();

        when(ptProfileRepository.findByIdAndGymProfile_User_Username(5L, "gym1")).thenReturn(Optional.of(pt));
        when(ptCertificationRepository.findForUpdateByIdAndPtProfile_Id(12L, 5L)).thenReturn(Optional.of(cert));

        assertThatThrownBy(() -> service.reviewCertification("gym1", 5L, 12L, false))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
        verify(notifications, never()).ptCertificationDecided(any(), anyBoolean());
    }

    @Test
    void listPendingCertifications_returnsPagedPendingForApprovedGym() {
        GymProfile gym = GymProfile.builder().id(8L).verificationStatus(VerificationStatus.APPROVED).build();
        PtProfile pt = ownedPt(5L, VerificationStatus.APPROVED);
        PtCertification cert = PtCertification.builder()
                .id(15L).ptProfile(pt).name("Yoga 200h").reviewStatus(VerificationStatus.PENDING).build();
        PageRequest pageable = PageRequest.of(0, 10);

        when(gyms.requireApprovedGym("gym1")).thenReturn(gym);
        when(ptCertificationRepository.findByPtProfile_GymProfile_IdAndReviewStatusOrderByIdDesc(
                8L, VerificationStatus.PENDING, pageable))
                .thenReturn(new PageImpl<>(List.of(cert), pageable, 1));

        PageResponse<PendingPtCertificationResponse> page = service.listPendingCertifications("gym1", pageable);

        assertThat(page.getTotalElements()).isEqualTo(1);
        assertThat(page.getContent().getFirst().ptId()).isEqualTo(5L);
        assertThat(page.getContent().getFirst().certificate().getName()).isEqualTo("Yoga 200h");
    }

    @Test
    void addDocument_checksOwnedAttachmentAndSaves() {
        PtProfile pt = ownedPt(5L, VerificationStatus.APPROVED);
        String url = "/api/files/documents/id-card.pdf";
        when(ptProfileRepository.findByIdAndGymProfile_User_Username(5L, "gym1")).thenReturn(Optional.of(pt));
        when(ptDocumentRepository.save(any(PtDocument.class))).thenAnswer(inv -> {
            PtDocument d = inv.getArgument(0);
            d.setId(33L);
            return d;
        });

        PtDocumentResponse res = service.addDocument("gym1", 5L,
                PtDocumentDto.builder().documentType("ID_CARD").fileUrl(url).build());

        verify(privateDocuments).requireOwnedAttachment("gym1", url);
        assertThat(res.getId()).isEqualTo(33L);
        assertThat(res.getDocumentType()).isEqualTo("ID_CARD");
        assertThat(res.getFileUrl()).isEqualTo(url);
    }

    @Test
    void requireOwnedPt_rejectsSuspendedOrUnapprovedGymAndUnknownPt() {
        PtProfile suspendedGymPt = ownedPt(5L, VerificationStatus.SUSPENDED);
        when(ptProfileRepository.findByIdAndGymProfile_User_Username(5L, "gym1"))
                .thenReturn(Optional.of(suspendedGymPt));

        assertThatThrownBy(() -> service.listCertifications("gym1", 5L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("APPROVED")
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        PtProfile pendingGymPt = ownedPt(6L, VerificationStatus.PENDING);
        when(ptProfileRepository.findByIdAndGymProfile_User_Username(6L, "gym1"))
                .thenReturn(Optional.of(pendingGymPt));

        assertThatThrownBy(() -> service.addCertification("gym1", 6L,
                CertificationRequest.builder().name("X").build()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);

        when(ptProfileRepository.findByIdAndGymProfile_User_Username(99L, "gym1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.deleteDocument("gym1", 99L, 1L))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(ptCertificationRepository, never()).save(any());
        verify(ptDocumentRepository, never()).delete(any());
        verify(privateDocuments, never()).requireOwnedCertificationFile(anyString(), anyString());
    }
}
