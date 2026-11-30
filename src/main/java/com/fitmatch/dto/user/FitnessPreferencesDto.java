package com.fitmatch.dto.user;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FitnessPreferencesDto {

    private List<@jakarta.validation.constraints.NotBlank String> styles;
    @jakarta.validation.constraints.Size(max = 255)
    private String frequency;
    @jakarta.validation.constraints.Size(max = 255)
    private String equipmentAccess;
    private String injuries;
}
