package com.fitmatch.service.support;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.dto.gym.GymPricingLimitsResponse;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.service.SystemConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

@Component
@RequiredArgsConstructor
public class GymPricingPolicy {

    public static final String MAX_TICKET_PRICE_KEY = "gym.pricing.max-ticket-price";
    public static final String MAX_PT_SURCHARGE_KEY = "gym.pricing.max-pt-surcharge-per-day";
    // Whole VND within the catalog's DECIMAL(12,2) columns. Admin can lower this.
    public static final long MAX_PRICE = 9_999_999_999L;

    private final SystemConfigService systemConfigService;

    public static boolean isPriceLimitKey(String key) {
        return MAX_TICKET_PRICE_KEY.equals(key) || MAX_PT_SURCHARGE_KEY.equals(key);
    }

    @Transactional(readOnly = true)
    public GymPricingLimitsResponse limits() {
        return new GymPricingLimitsResponse(limit(MAX_TICKET_PRICE_KEY), limit(MAX_PT_SURCHARGE_KEY));
    }

    @Transactional(readOnly = true)
    public void validate(BigDecimal ticketPrice, BigDecimal ptSurchargePerDay) {
        GymPricingLimitsResponse limits = limits();
        requireWithinLimit(ticketPrice, limits.maxTicketPrice(), "Giá vé");
        requireWithinLimit(ptSurchargePerDay, limits.maxPtSurchargePerDay(), "Phụ phí PT mỗi ngày");
    }

    private long limit(String key) {
        Long configured = systemConfigService.findLong(key);
        return configured != null && configured > 0 && configured <= MAX_PRICE ? configured : MAX_PRICE;
    }

    private void requireWithinLimit(BigDecimal price, long max, String label) {
        if (price != null && price.compareTo(BigDecimal.valueOf(max)) > 0) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    label + " không được vượt quá " + max + " VND do quản trị viên quy định");
        }
    }
}
