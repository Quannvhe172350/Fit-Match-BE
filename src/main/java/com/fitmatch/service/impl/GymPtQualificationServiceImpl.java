package com.fitmatch.service.impl;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.VerificationStatus;
import com.fitmatch.common.response.PageResponse;
import com.fitmatch.dto.pt.CertificationRequest;
import com.fitmatch.dto.pt.CertificationResponse;
import com.fitmatch.dto.pt.PtDocumentDto;
import com.fitmatch.dto.pt.PtDocumentResponse;
import com.fitmatch.dto.pt.PendingPtCertificationResponse;
import com.fitmatch.entity.PtCertification;
import com.fitmatch.entity.PtDocument;
import com.fitmatch.entity.PtProfile;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.repository.PtCertificationRepository;
import com.fitmatch.repository.PtDocumentRepository;
import com.fitmatch.repository.PtProfileRepository;
import com.fitmatch.service.GymPtQualificationService;
import com.fitmatch.service.support.GymProfileResolver;
import com.fitmatch.service.support.NotificationDispatcher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class GymPtQualificationServiceImpl implements GymPtQualificationService {

    private final PtProfileRepository ptProfileRepository;
    private final PtCertificationRepository ptCertificationRepository;
    private final PtDocumentRepository ptDocumentRepository;
    private final com.fitmatch.service.support.PrivateDocumentAccess privateDocuments;
    private final GymProfileResolver gyms;
    private final NotificationDispatcher notifications;

    @Override
    @Transactional
    public CertificationResponse addCertification(String gymUsername, Long ptId, CertificationRequest request) {
        PtProfile pt = requireOwnedPt(gymUsername, ptId);
        PtCertification cert = ptCertificationRepository.save(PtCertification.builder()
                .ptProfile(pt)
                .name(request.getName())
                .issuingOrganization(request.getIssuingOrganization())
                .issueDate(request.getIssueDate())
                .expiryDate(request.getExpiryDate())
                .credentialUrl(validateCertificateFile(gymUsername, request.getCredentialUrl()))
                .build());
        log.info("Certification {} added to PT {} by gym {}", cert.getId(), ptId, gymUsername);
        return CertificationResponse.of(cert);
    }

    @Override
    @Transactional
    public CertificationResponse updateCertification(String gymUsername, Long ptId, Long certId,
                                                     CertificationRequest request) {
        requireOwnedPt(gymUsername, ptId);
        PtCertification cert = ptCertificationRepository.findForUpdateByIdAndPtProfile_Id(certId, ptId)
                .orElseThrow(() -> new ResourceNotFoundException("Certification", certId));
        if (cert.getReviewStatus() != VerificationStatus.APPROVED) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Chỉ sửa được chứng chỉ đã duyệt");
        }
        cert.setName(request.getName());
        cert.setIssuingOrganization(request.getIssuingOrganization());
        cert.setIssueDate(request.getIssueDate());
        cert.setExpiryDate(request.getExpiryDate());
        if (!java.util.Objects.equals(cert.getCredentialUrl(), request.getCredentialUrl())) {
            cert.setCredentialUrl(validateCertificateFile(gymUsername, request.getCredentialUrl()));
        }
        ptCertificationRepository.save(cert);
        log.info("Certification {} of PT {} updated by gym {}", certId, ptId, gymUsername);
        return CertificationResponse.of(cert);
    }

    @Override
    @Transactional
    public void deleteCertification(String gymUsername, Long ptId, Long certId) {
        requireOwnedPt(gymUsername, ptId);
        PtCertification cert = ptCertificationRepository.findByIdAndPtProfile_Id(certId, ptId)
                .orElseThrow(() -> new ResourceNotFoundException("Certification", certId));
        ptCertificationRepository.delete(cert);
        log.info("Certification {} of PT {} deleted by gym {}", certId, ptId, gymUsername);
    }

    @Override
    @Transactional(readOnly = true)
    public List<CertificationResponse> listCertifications(String gymUsername, Long ptId) {
        requireOwnedPt(gymUsername, ptId);
        return ptCertificationRepository.findByPtProfile_Id(ptId).stream()
                .map(CertificationResponse::of).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<PendingPtCertificationResponse> listPendingCertifications(String gymUsername, Pageable pageable) {
        Long gymId = gyms.requireApprovedGym(gymUsername).getId();
        return PageResponse.of(ptCertificationRepository
                .findByPtProfile_GymProfile_IdAndReviewStatusOrderByIdDesc(gymId, VerificationStatus.PENDING, pageable),
                PendingPtCertificationResponse::of);
    }

    @Override
    @Transactional
    public CertificationResponse reviewCertification(String gymUsername, Long ptId, Long certId, boolean approved) {
        requireOwnedPt(gymUsername, ptId);
        PtCertification cert = ptCertificationRepository.findForUpdateByIdAndPtProfile_Id(certId, ptId)
                .orElseThrow(() -> new ResourceNotFoundException("Certification", certId));
        VerificationStatus decision = approved ? VerificationStatus.APPROVED : VerificationStatus.REJECTED;
        if (cert.getReviewStatus() == decision) return CertificationResponse.of(cert);
        if (cert.getReviewStatus() != VerificationStatus.PENDING) {
            throw new BusinessException(ErrorCode.INVALID_STATE, "Chứng chỉ không còn chờ duyệt");
        }
        cert.setReviewStatus(decision);
        notifications.ptCertificationDecided(cert, approved);
        return CertificationResponse.of(cert);
    }

    @Override
    @Transactional
    public PtDocumentResponse addDocument(String gymUsername, Long ptId, PtDocumentDto request) {
        privateDocuments.requireOwnedAttachment(gymUsername, request.getFileUrl());
        PtProfile pt = requireOwnedPt(gymUsername, ptId);
        PtDocument doc = ptDocumentRepository.save(PtDocument.builder()
                .ptProfile(pt)
                .documentType(request.getDocumentType())
                .fileUrl(request.getFileUrl())
                .build());
        log.info("Document {} added to PT {} by gym {}", doc.getId(), ptId, gymUsername);
        return PtDocumentResponse.of(doc);
    }

    @Override
    @Transactional
    public void deleteDocument(String gymUsername, Long ptId, Long documentId) {
        requireOwnedPt(gymUsername, ptId);
        PtDocument doc = ptDocumentRepository.findByIdAndPtProfile_Id(documentId, ptId)
                .orElseThrow(() -> new ResourceNotFoundException("PT document", documentId));
        ptDocumentRepository.delete(doc);
        log.info("Document {} of PT {} deleted by gym {}", documentId, ptId, gymUsername);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PtDocumentResponse> listDocuments(String gymUsername, Long ptId) {
        requireOwnedPt(gymUsername, ptId);
        return ptDocumentRepository.findByPtProfile_Id(ptId).stream()
                .map(PtDocumentResponse::of).toList();
    }

    private String validateCertificateFile(String username, String url) {
        return url == null || url.isBlank() ? null : privateDocuments.requireOwnedCertificationFile(username, url);
    }

    /** PT phải thuộc Gym của operator đang đăng nhập (chống IDOR) và Gym phải còn APPROVED. */
    private PtProfile requireOwnedPt(String gymUsername, Long ptId) {
        PtProfile pt = ptProfileRepository.findByIdAndGymProfile_User_Username(ptId, gymUsername)
                .orElseThrow(() -> new ResourceNotFoundException("PT profile", ptId));
        // P1-1.2: Gym bị đình chỉ / chưa duyệt không được quản lý chứng chỉ/hồ sơ PT. null-safe.
        if (pt.getGymProfile() != null
                && pt.getGymProfile().getVerificationStatus() != com.fitmatch.common.enums.VerificationStatus.APPROVED) {
            throw new com.fitmatch.exception.BusinessException(com.fitmatch.common.enums.ErrorCode.INVALID_STATE,
                    "Gym must be APPROVED to manage its trainers (current: "
                            + pt.getGymProfile().getVerificationStatus() + ")");
        }
        return pt;
    }
}
