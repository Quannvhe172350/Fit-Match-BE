package com.fitmatch.dto.pt;

import com.fitmatch.entity.PtCertification;

public record PendingPtCertificationResponse(Long ptId, String ptName, CertificationResponse certificate) {
    public static PendingPtCertificationResponse of(PtCertification item) {
        var trainer = item.getPtProfile();
        return new PendingPtCertificationResponse(trainer.getId(), trainer.getDisplayName(),
                CertificationResponse.of(item));
    }
}
