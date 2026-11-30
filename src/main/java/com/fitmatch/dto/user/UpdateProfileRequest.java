package com.fitmatch.dto.user;

import com.fitmatch.common.enums.Gender;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateProfileRequest {

    @Size(max = 255)
    @jakarta.validation.constraints.Pattern(regexp = "(?s).*[^\\p{Z}\\s].*")
    private String fullName;

    @Email(message = "Email must be valid")
    @Size(min = 1, max = 255, message = "Email must be valid")
    private String email;

    @Size(max = 30)
    @com.fitmatch.common.validation.VietnamPhone
    private String phone;

    private Gender gender;

    @Size(max = 255)
    private String location;

    @Size(max = 255)
    private String avatarUrl;

    @Positive(message = "Height must be positive")
    private Double height;

    @Positive(message = "Weight must be positive")
    private Double weight;

    @Size(max = 255)
    private String mainGoal;

    @Valid
    private EmergencyContactDto emergencyContact;

    @Valid
    private FitnessPreferencesDto fitnessPreferences;
}
