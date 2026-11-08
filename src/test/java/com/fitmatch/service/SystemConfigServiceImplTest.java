package com.fitmatch.service;

import com.fitmatch.common.AuditActions;
import com.fitmatch.entity.SystemConfig;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.repository.SystemConfigRepository;
import com.fitmatch.service.impl.SystemConfigServiceImpl;
import com.fitmatch.service.support.GymPricingPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SystemConfigServiceImplTest {
    @Mock private SystemConfigRepository repository;
    @Mock private AuditService audit;
    @InjectMocks private SystemConfigServiceImpl service;

    private SystemConfig config(String key) {
        var config = SystemConfig.builder().configKey(key).configValue("9999999999").build();
        when(repository.findByConfigKey(key)).thenReturn(Optional.of(config));
        return config;
    }

    @ParameterizedTest
    @ValueSource(strings = {GymPricingPolicy.MAX_TICKET_PRICE_KEY, GymPricingPolicy.MAX_PT_SURCHARGE_KEY})
    void adminCanSetCurrencyValuesAboveDurationLimitAndChangesAreAudited(String key) {
        config(key);
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        assertThat(service.update(key, " 2000000 ").getValue()).isEqualTo("2000000");
        verify(audit).record(AuditActions.SYSTEM_CONFIG_CHANGE, "SystemConfig", key, "9999999999 -> 2000000");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "10000000000", "100.50", "abc", "9223372036854775808"})
    void invalidPriceCapsAreRejectedWithoutSaving(String value) {
        var config = config(GymPricingPolicy.MAX_TICKET_PRICE_KEY);
        assertThatThrownBy(() -> service.update(GymPricingPolicy.MAX_TICKET_PRICE_KEY, value))
                .isInstanceOf(BusinessException.class);
        assertThat(config.getConfigValue()).isEqualTo("9999999999");
        verify(repository, never()).save(any());
        verifyNoInteractions(audit);
    }

    @Test
    void durationConfigsKeepTheirExistingLimit() {
        config("dispute.open-window-days");
        assertThatThrownBy(() -> service.update("dispute.open-window-days", "3651"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("3650");
    }
}
