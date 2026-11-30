package com.fitmatch.service;

import com.fitmatch.dto.pt.CertificationRequest;
import com.fitmatch.common.enums.VerificationStatus;
import com.fitmatch.dto.pt.CertificationResponse;
import com.fitmatch.entity.PtCertification;
import com.fitmatch.entity.GymProfile;
import com.fitmatch.entity.PtProfile;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.repository.PtCertificationRepository;
import com.fitmatch.repository.PtProfileRepository;
import com.fitmatch.service.impl.PtCertificationServiceImpl;
import com.fitmatch.service.support.NotificationDispatcher;
import com.fitmatch.service.support.PrivateDocumentAccess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PtCertificationServiceImplTest {

    @Mock private PtCertificationRepository certificationRepository;
    @Mock private PtProfileRepository ptProfileRepository;
    @Mock private PrivateDocumentAccess privateDocuments;
    @Mock private NotificationDispatcher notifications;
    @InjectMocks private PtCertificationServiceImpl service;

    @Test
    void add_persistsForOwnerAndStartsPending() {
        PtProfile profile = PtProfile.builder().id(1L).gymProfile(GymProfile.builder().id(8L).build()).build();
        String proofFile = "/api/files/documents/proof.pdf";
        when(ptProfileRepository.findByUser_Username("john")).thenReturn(Optional.of(profile));
        when(privateDocuments.requireOwnedCertificationFile("john", proofFile)).thenReturn(proofFile);
        when(certificationRepository.save(any(PtCertification.class))).thenAnswer(inv -> {
            PtCertification c = inv.getArgument(0);
            c.setId(7L);
            return c;
        });

        CertificationResponse res = service.add("john",
                CertificationRequest.builder().name("NASM").credentialUrl(proofFile).build());

        assertThat(res.getId()).isEqualTo(7L);
        assertThat(res.getName()).isEqualTo("NASM");
        assertThat(res.getReviewStatus()).isEqualTo(VerificationStatus.PENDING);
        assertThat(res.getCredentialUrl()).isEqualTo(proofFile);
        verify(notifications).ptCertificationSubmitted(any(PtCertification.class));
    }

    @Test
    void updateOfApprovedCertificateRequiresReviewAgain() {
        String proof = "/api/files/documents/proof.pdf";
        PtProfile profile = PtProfile.builder().id(1L).gymProfile(GymProfile.builder().id(8L).build()).build();
        PtCertification current = PtCertification.builder().id(7L).name("Original").ptProfile(profile)
                .reviewStatus(VerificationStatus.APPROVED).build();
        when(certificationRepository.findForUpdateByIdAndPtProfile_User_Username(7L, "john"))
                .thenReturn(Optional.of(current));
        when(privateDocuments.requireOwnedCertificationFile("john", proof)).thenReturn(proof);

        var result = service.update("john", 7L, CertificationRequest.builder().name("Edited").credentialUrl(proof).build());

        assertThat(result.getReviewStatus()).isEqualTo(VerificationStatus.PENDING);
        assertThat(result.getCredentialUrl()).isEqualTo(proof);
        verify(notifications).ptCertificationSubmitted(current);
    }

    @Test
    void publicCertificateOmitsPrivateProofUrl() {
        var data = CertificationResponse.publicOf(PtCertification.builder().name("Course")
                .credentialUrl("/api/files/documents/proof.pdf").build());

        assertThat(data.getName()).isEqualTo("Course");
        assertThat(data.getCredentialUrl()).isNull();
    }

    @Test
    void delete_notOwned_throwsNotFound() {
        when(certificationRepository.findForUpdateByIdAndPtProfile_User_Username(99L, "john"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.delete("john", 99L))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(certificationRepository, never()).delete(any());
    }
}
