package com.fitmatch.dto.gym;

/** Giá vé cho cả gói; phụ phí PT cho mỗi ngày tập, đơn vị VND. */
public record GymPricingLimitsResponse(long maxTicketPrice, long maxPtSurchargePerDay) {
}
