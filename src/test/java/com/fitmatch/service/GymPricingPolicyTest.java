package com.fitmatch.service;

import com.fitmatch.exception.BusinessException;
import com.fitmatch.service.support.GymPricingPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GymPricingPolicyTest {
    @Mock private SystemConfigService configs;

    @Test
    void limitsAreInclusiveAndPtIsOptional() {
        when(configs.findLong(GymPricingPolicy.MAX_TICKET_PRICE_KEY)).thenReturn(1_000_000L);
        when(configs.findLong(GymPricingPolicy.MAX_PT_SURCHARGE_KEY)).thenReturn(200_000L);
        var policy = new GymPricingPolicy(configs);

        assertThatCode(() -> policy.validate(new BigDecimal("1000000.00"), new BigDecimal("200000.00")))
                .doesNotThrowAnyException();
        assertThatCode(() -> policy.validate(BigDecimal.ZERO, null)).doesNotThrowAnyException();
        assertThatCode(() -> policy.validate(BigDecimal.ZERO, BigDecimal.ZERO)).doesNotThrowAnyException();
        assertThatThrownBy(() -> policy.validate(new BigDecimal("1000000.01"), null))
                .isInstanceOf(BusinessException.class).hasMessageContaining("Giá vé");
        assertThatThrownBy(() -> policy.validate(BigDecimal.ZERO, new BigDecimal("200000.01")))
                .isInstanceOf(BusinessException.class).hasMessageContaining("PT");
    }

    @Test
    void adminChangesAreReadWithoutRestart() {
        when(configs.findLong(GymPricingPolicy.MAX_TICKET_PRICE_KEY)).thenReturn(1_000_000L, 500_000L);
        var policy = new GymPricingPolicy(configs);
        assertThatCode(() -> policy.validate(new BigDecimal("750000"), null)).doesNotThrowAnyException();
        assertThatThrownBy(() -> policy.validate(new BigDecimal("750000"), null))
                .isInstanceOf(BusinessException.class).hasMessageContaining("500000");
    }

    @Test
    void missingOrInvalidConfigFallsBackToStorageCeiling() {
        var policy = new GymPricingPolicy(configs);
        assertThat(policy.limits().maxTicketPrice()).isEqualTo(GymPricingPolicy.MAX_PRICE);
        when(configs.findLong(GymPricingPolicy.MAX_TICKET_PRICE_KEY)).thenReturn(-1L);
        when(configs.findLong(GymPricingPolicy.MAX_PT_SURCHARGE_KEY)).thenReturn(Long.MAX_VALUE);
        assertThat(policy.limits().maxTicketPrice()).isEqualTo(GymPricingPolicy.MAX_PRICE);
        assertThat(policy.limits().maxPtSurchargePerDay()).isEqualTo(GymPricingPolicy.MAX_PRICE);
    }
}
