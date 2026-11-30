package com.fitmatch.dto.pt;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;

/**
 * Gym cập nhật một phần hồ sơ PT thuộc quyền quản lý (UC-019). Field null = giữ nguyên.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateGymPtRequest {

    @Email
    @Size(max = 255)
    @Pattern(regexp = ".*\\S.*")
    private String email;

    @Size(max = 120)
    private String displayName;

    @Size(max = 2000)
    private String bio;

    @Size(max = 255)
    private String specialization;

    @Size(max = 255)
    private String serviceArea;

    private Integer experienceYears;

    private LocalDate birthDate;

    /** Explicit removal preserves the existing null-means-unchanged update contract. */
    private boolean clearExperienceYears;

    /** Số điện thoại bắt buộc. Nếu không gửi, hồ sơ phải có sẵn số. */
    @Size(max = 30)
    @com.fitmatch.common.validation.VietnamPhone
    private String phone;
}
