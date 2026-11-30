package com.fitmatch.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.fitmatch.common.enums.TicketKind;
import com.fitmatch.dto.gym.BranchRequest;
import com.fitmatch.dto.pt.CertificationRequest;
import com.fitmatch.dto.pt.CreateGymPtRequest;
import com.fitmatch.dto.pt.UpdateGymPtRequest;
import com.fitmatch.dto.ticket.GroupClassRequest;
import com.fitmatch.dto.ticket.TicketTypeRequest;
import com.fitmatch.dto.user.EmergencyContactDto;
import com.fitmatch.dto.user.UpdateProfileRequest;
import com.fitmatch.entity.PlatformTicketConfig;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@JsonTest
class ValidationInputContractTest {
    @Autowired private ObjectMapper json;

    @Test
    void rejectsFractionalInputForIntegerFieldsWithoutChangingDecimalAmounts() throws Exception {
        assertThatThrownBy(() -> json.readValue("{\"experienceYears\":1.5}", CreateGymPtRequest.class))
                .isInstanceOf(MismatchedInputException.class);
        assertThatThrownBy(() -> json.readValue("{\"experienceYears\":1.5}", UpdateGymPtRequest.class))
                .isInstanceOf(MismatchedInputException.class);
        assertThatThrownBy(() -> json.readValue("{\"capacity\":2.5}", BranchRequest.class))
                .isInstanceOf(JsonMappingException.class);
        assertThatThrownBy(() -> json.readValue("{\"capacity\":2.5}", GroupClassRequest.class))
                .isInstanceOf(MismatchedInputException.class);
        assertThatThrownBy(() -> json.readValue("{\"dayCount\":2.5}", TicketTypeRequest.class))
                .isInstanceOf(MismatchedInputException.class);
        assertThat(json.readValue("{\"price\":2.5}", TicketTypeRequest.class).getPrice())
                .isEqualByComparingTo("2.5");
    }

    @Test
    void rejectsReversedCertificateDatesAndNullOrNonPositiveBranchIds() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            LocalDate issueDate = LocalDate.of(2026, 11, 26);
            var cert = CertificationRequest.builder().name("Certification").issueDate(issueDate)
                    .expiryDate(issueDate.minusDays(1)).build();
            assertThat(validator.validate(cert)).anyMatch(v -> v.getPropertyPath().toString().equals("dateRangeValid"));
            cert.setExpiryDate(issueDate);
            assertThat(validator.validate(cert)).isEmpty();

            var pt = CreateGymPtRequest.builder().username("trainer").email("trainer@example.test")
                    .password("Example123").displayName("Trainer").branchIds(Arrays.asList(null, 0L)).build();
            assertThat(validator.validate(pt)).hasSize(2)
                    .allMatch(v -> v.getPropertyPath().toString().startsWith("branchIds"));

            var ticket = TicketTypeRequest.builder().name("Package").kind(TicketKind.PACKAGE)
                    .price(BigDecimal.ZERO).minutesPerDay(60).dayCount(PlatformTicketConfig.MAX_PACKAGE_DAYS + 1)
                    .branchIds(Arrays.asList((Long) null)).build();
            assertThat(validator.validate(ticket)).hasSize(2)
                    .anyMatch(v -> v.getPropertyPath().toString().equals("dayCount"))
                    .anyMatch(v -> v.getPropertyPath().toString().startsWith("branchIds"));
        }
    }

    @Test
    void rejectsFractionalGroupClassDurationAndMinParticipants() {
        assertThatThrownBy(() -> json.readValue("{\"durationMinutes\":1.5}", GroupClassRequest.class))
                .isInstanceOf(MismatchedInputException.class);
        assertThatThrownBy(() -> json.readValue("{\"minParticipants\":1.5}", GroupClassRequest.class))
                .isInstanceOf(MismatchedInputException.class);
    }

    @Test
    void validatesEmergencyContactUpdateProfileAndUpdatePtContracts() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();

            assertThat(validator.validate(EmergencyContactDto.builder().phone("").build())).isEmpty();
            assertThat(validator.validate(EmergencyContactDto.builder().phone("0901234567").build())).isEmpty();
            assertThat(validator.validate(EmergencyContactDto.builder().phone("   ").build()))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("phone"));
            assertThat(validator.validate(EmergencyContactDto.builder().phone("0123456789").build()))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("phone"));

            assertThat(validator.validate(UpdateProfileRequest.builder().fullName("   ").build()))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("fullName"));
            assertThat(validator.validate(UpdateProfileRequest.builder().fullName("").build()))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("fullName"));
            assertThat(validator.validate(UpdateProfileRequest.builder().fullName("Nguyen Van A").build())).isEmpty();

            assertThat(validator.validate(UpdateGymPtRequest.builder().email("").build()))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("email"));
            assertThat(validator.validate(UpdateGymPtRequest.builder().email("   ").build()))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("email"));
            assertThat(validator.validate(UpdateGymPtRequest.builder().email("pt@example.test").build())).isEmpty();
        }
    }

    @Test
    void enforcesGroupClassAndTicketTypeBounds() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();

            var validGroup = new GroupClassRequest(
                    "Morning Yoga", 1L, 2L, LocalDate.of(2026, 12, 1), LocalTime.of(8, 0),
                    60, BigDecimal.valueOf(100_000), 10, "Desc", BigDecimal.ZERO, 2);
            assertThat(validator.validate(validGroup)).isEmpty();

            var lowBoundsGroup = new GroupClassRequest(
                    "Morning Yoga", 1L, 2L, LocalDate.of(2026, 12, 1), LocalTime.of(8, 0),
                    0, BigDecimal.ZERO, 1, null, BigDecimal.valueOf(-1), 0);
            assertThat(validator.validate(lowBoundsGroup))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("durationMinutes"))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("price"))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("capacity"))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("ptPrice"))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("minParticipants"));

            var highBoundsGroup = new GroupClassRequest(
                    "Morning Yoga", 1L, 2L, LocalDate.of(2026, 12, 1), LocalTime.of(8, 0),
                    721, BigDecimal.valueOf(100_000), 1001, null, null, 1001);
            assertThat(validator.validate(highBoundsGroup))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("durationMinutes"))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("capacity"))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("minParticipants"));

            var invalidTicketLow = TicketTypeRequest.builder()
                    .name("Day").kind(TicketKind.DAY).minutesPerDay(0)
                    .price(BigDecimal.valueOf(-1)).ptSurchargePerDay(BigDecimal.valueOf(-1))
                    .branchIds(List.of()).build();
            assertThat(validator.validate(invalidTicketLow))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("minutesPerDay"))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("price"))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("ptSurchargePerDay"))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("branchIds"));

            var invalidTicketHigh = TicketTypeRequest.builder()
                    .name("Day").kind(TicketKind.DAY).minutesPerDay(481)
                    .price(BigDecimal.ZERO).branchIds(List.of(1L)).build();
            assertThat(validator.validate(invalidTicketHigh))
                    .anyMatch(v -> v.getPropertyPath().toString().equals("minutesPerDay"));
        }
    }
}
