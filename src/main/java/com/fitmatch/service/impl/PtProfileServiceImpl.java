package com.fitmatch.service.impl;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.VerificationStatus;
import com.fitmatch.dto.pt.CertificationResponse;
import com.fitmatch.dto.pt.PtDocumentDto;
import com.fitmatch.dto.pt.PtProfileResponse;
import com.fitmatch.dto.pt.PtPublicProfileResponse;
import com.fitmatch.dto.pt.SubmitPtRegistrationRequest;
import com.fitmatch.dto.pt.UpdatePtProfileRequest;
import com.fitmatch.entity.PtDocument;
import com.fitmatch.entity.PtProfile;
import com.fitmatch.entity.User;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.repository.PtCertificationRepository;
import com.fitmatch.repository.PtDocumentRepository;
import com.fitmatch.repository.PtProfileRepository;
import com.fitmatch.repository.UserRepository;
import com.fitmatch.service.PtProfileService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class PtProfileServiceImpl implements PtProfileService {

    private final PtProfileRepository ptProfileRepository;
    private final PtDocumentRepository ptDocumentRepository;
    private final PtCertificationRepository ptCertificationRepository;
    private final UserRepository userRepository;
    private final com.fitmatch.service.support.PrivateDocumentAccess privateDocuments;
    private final com.fitmatch.service.support.PtAvatarResolver ptAvatarResolver;

    @Override
    @Transactional
    public PtProfileResponse submitRegistration(String username, SubmitPtRegistrationRequest request) {
        if (ptProfileRepository.existsByUser_Username(username)) {
            throw new BusinessException(ErrorCode.PROFILE_EXISTS,
                    "A PT profile already exists. Use update or resubmit instead.");
        }
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new ResourceNotFoundException("User", username));

        request.getDocuments().forEach(d -> privateDocuments.requireOwnedAttachment(username, d.getFileUrl()));
        PtProfile profile = ptProfileRepository.save(PtProfile.builder()
                .user(user)
                .displayName(request.getDisplayName())
                .bio(request.getBio())
                .serviceArea(request.getServiceArea())
                .specialization(request.getSpecialization())
                .experienceYears(request.getExperienceYears())
                .verificationStatus(VerificationStatus.PENDING)
                .active(false)
                .build());

        List<PtDocument> documents = request.getDocuments().stream()
                .map(d -> PtDocument.builder()
                        .ptProfile(profile)
                        .documentType(d.getDocumentType())
                        .fileUrl(d.getFileUrl())
                        .build())
                .toList();
        ptDocumentRepository.saveAll(documents);

        log.info("PT registration submitted by {} (profile {})", username, profile.getId());
        return PtProfileResponse.of(profile, documents.stream().map(PtDocumentDto::of).toList());
    }

    @Override
    @Transactional
    public PtProfileResponse updateProfile(String username, UpdatePtProfileRequest request) {
        PtProfile profile = requireOwnProfile(username);
        // UC-007: PT chỉ tự sửa phần giới thiệu cá nhân (displayName, bio).
        // specialization/serviceArea/experienceYears là hồ sơ năng lực do Gym quản lý (UC-019/020).
        if (request.getServiceArea() != null || request.getSpecialization() != null
                || request.getExperienceYears() != null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "Only displayName and bio can be self-updated; qualification fields are managed by your gym");
        }
        if (request.getDisplayName() != null) {
            profile.setDisplayName(request.getDisplayName());
        }
        if (request.getBio() != null) {
            profile.setBio(request.getBio());
        }
        ptProfileRepository.save(profile);
        log.info("PT profile updated by {}", username);
        return toResponse(profile);
    }

    @Override
    @Transactional(readOnly = true)
    public PtProfileResponse getOwnProfile(String username) {
        PtProfile profile = requireOwnProfile(username);
        return toResponse(profile);
    }

    @Override
    @Transactional
    public PtProfileResponse resubmitRegistration(String username, SubmitPtRegistrationRequest request) {
        PtProfile profile = requireOwnProfile(username);

        if (profile.getVerificationStatus() != VerificationStatus.REJECTED) {
            throw new BusinessException(ErrorCode.INVALID_STATE,
                    "Only a REJECTED application can be resubmitted (current: " + profile.getVerificationStatus() + ")");
        }

        profile.setDisplayName(request.getDisplayName());
        profile.setBio(request.getBio());
        profile.setServiceArea(request.getServiceArea());
        profile.setSpecialization(request.getSpecialization());
        profile.setExperienceYears(request.getExperienceYears());
        profile.setVerificationStatus(VerificationStatus.PENDING);
        profile.setRejectionReason(null);
        ptProfileRepository.save(profile);

        // Thay thế toàn bộ tài liệu cũ bằng bộ mới.
        var existingUrls = ptDocumentRepository.findByPtProfile_Id(profile.getId()).stream()
                .map(PtDocument::getFileUrl)
                .collect(java.util.stream.Collectors.toSet());
        request.getDocuments().stream()
                .filter(document -> !existingUrls.contains(document.getFileUrl()))
                .forEach(document -> privateDocuments.requireOwnedAttachment(username, document.getFileUrl()));
        ptDocumentRepository.deleteByPtProfile_Id(profile.getId());
        List<PtDocument> documents = request.getDocuments().stream()
                .map(d -> PtDocument.builder()
                        .ptProfile(profile)
                        .documentType(d.getDocumentType())
                        .fileUrl(d.getFileUrl())
                        .build())
                .toList();
        ptDocumentRepository.saveAll(documents);

        log.info("PT registration resubmitted by {} (profile {})", username, profile.getId());
        return PtProfileResponse.of(profile, documents.stream().map(PtDocumentDto::of).toList());
    }

    @Override
    @Transactional(readOnly = true)
    public PtPublicProfileResponse getOwnPublicPreview(String username) {
        PtProfile profile = requireOwnProfile(username);
        var response = PtPublicProfileResponse.of(profile, certificationsOf(profile.getId()));
        response.setAvatarUrl(ptAvatarResolver.urlOf(profile.getId()));
        return response;
    }

    private List<CertificationResponse> certificationsOf(Long profileId) {
        return ptCertificationRepository.findByPtProfile_Id(profileId).stream()
                .filter(cert -> cert.getReviewStatus() == com.fitmatch.common.enums.VerificationStatus.APPROVED)
                .map(CertificationResponse::publicOf).toList();
    }

    /** Lấy hồ sơ PT của chính user, ném 404 nếu chưa nộp. */
    private PtProfile requireOwnProfile(String username) {
        return ptProfileRepository.findByUser_Username(username)
                .orElseThrow(() -> new ResourceNotFoundException("PT profile for user", username));
    }

    private PtProfileResponse toResponse(PtProfile profile) {
        List<PtDocumentDto> docs = ptDocumentRepository.findByPtProfile_Id(profile.getId()).stream()
                .map(PtDocumentDto::of).toList();
        PtProfileResponse response = PtProfileResponse.of(profile, docs);
        response.setAvatarUrl(ptAvatarResolver.urlOf(profile.getId()));
        return response;
    }
}
