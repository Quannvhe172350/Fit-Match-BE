package com.fitmatch.service.impl;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.VerificationStatus;
import com.fitmatch.dto.pt.CertificationRequest;
import com.fitmatch.dto.pt.CertificationResponse;
import com.fitmatch.entity.PtCertification;
import com.fitmatch.entity.PtProfile;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.repository.PtCertificationRepository;
import com.fitmatch.repository.PtProfileRepository;
import com.fitmatch.service.PtCertificationService;
import com.fitmatch.service.support.NotificationDispatcher;
import com.fitmatch.service.support.PrivateDocumentAccess;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class PtCertificationServiceImpl implements PtCertificationService {

    private final PtCertificationRepository certificationRepository;
    private final PtProfileRepository ptProfileRepository;
    private final PrivateDocumentAccess privateDocuments;
    private final NotificationDispatcher notifications;

    @Override
    @Transactional
    public CertificationResponse add(String username, CertificationRequest request) {
        PtProfile profile = ptProfileRepository.findByUser_Username(username)
                .orElseThrow(() -> new ResourceNotFoundException("PT profile for user", username));
        if (profile.getGymProfile() == null) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "PT chưa có phòng gym quản lý chứng chỉ");
        }
        String credential = privateDocuments.requireOwnedCertificationFile(username, request.getCredentialUrl());
        if (request.getIssueDate() != null && request.getExpiryDate() != null
                && request.getExpiryDate().isBefore(request.getIssueDate())) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Ngày hết hạn phải từ ngày cấp trở đi");
        }
        PtCertification cert = PtCertification.builder()
                .ptProfile(profile)
                .name(request.getName())
                .issuingOrganization(request.getIssuingOrganization())
                .issueDate(request.getIssueDate())
                .expiryDate(request.getExpiryDate())
                .credentialUrl(credential)
                .reviewStatus(VerificationStatus.PENDING)
                .build();
        cert = certificationRepository.save(cert);
        notifications.ptCertificationSubmitted(cert);
        log.info("PT {} added certification {}", username, cert.getId());
        return CertificationResponse.of(cert);
    }

    @Override
    @Transactional
    public CertificationResponse update(String username, Long certificationId, CertificationRequest request) {
        PtCertification cert = requireOwned(username, certificationId);
        if (cert.getPtProfile().getGymProfile() == null) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "PT chưa có phòng gym quản lý chứng chỉ");
        }
        String credential = privateDocuments.requireOwnedCertificationFile(username, request.getCredentialUrl());
        cert.setName(request.getName());
        cert.setIssuingOrganization(request.getIssuingOrganization());
        cert.setIssueDate(request.getIssueDate());
        cert.setExpiryDate(request.getExpiryDate());
        cert.setCredentialUrl(credential);
        cert.setReviewStatus(VerificationStatus.PENDING);
        notifications.ptCertificationSubmitted(cert);
        return CertificationResponse.of(cert);
    }

    @Override
    @Transactional
    public void delete(String username, Long certificationId) {
        PtCertification cert = requireOwned(username, certificationId);
        certificationRepository.delete(cert);
        log.info("PT {} deleted certification {}", username, certificationId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<CertificationResponse> list(String username) {
        PtProfile profile = ptProfileRepository.findByUser_Username(username)
                .orElseThrow(() -> new ResourceNotFoundException("PT profile for user", username));
        return certificationRepository.findByPtProfile_Id(profile.getId()).stream()
                .map(CertificationResponse::of).toList();
    }

    /** Định vị chứng chỉ và đảm bảo thuộc về user (chống IDOR). */
    private PtCertification requireOwned(String username, Long certificationId) {
        return certificationRepository.findForUpdateByIdAndPtProfile_User_Username(certificationId, username)
                .orElseThrow(() -> new ResourceNotFoundException("Certification", certificationId));
    }
}
