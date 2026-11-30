package com.fitmatch.dto.ticket;

import com.fitmatch.common.enums.TicketKind;
import com.fitmatch.entity.TicketType;
import com.fitmatch.entity.TicketTypeBranch;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * Một loại vé đang bán, kèm phòng gym bán nó — dùng cho trang duyệt vé công khai.
 *
 * <p>Khác {@link TicketTypeResponse} (dành cho gym tự quản lý catalog của mình,
 * nên không cần nhắc lại gym là ai) ở chỗ item ở đây đứng một mình trong danh
 * sách toàn sàn: không mang tên gym và chi nhánh thì người xem không biết mua ở
 * đâu, và FE không dựng được liên kết tới {@code /checkout}.
 */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MarketplaceTicketTypeResponse {

    private Long id;
    private String name;
    private String description;
    private TicketKind kind;
    private Integer dayCount;

    /** Độ dài mỗi buổi (phút). Null = không ràng buộc, độ dài do ca của gym quyết. */
    private Integer minutesPerDay;
    private BigDecimal price;
    private BigDecimal ptSurchargePerDay;

    /** Giá trọn gói khi có PT = price + ptSurchargePerDay * dayCount. */
    private BigDecimal priceWithPt;

    private Long gymId;
    private String gymName;
    private String gymCity;
    private String gymDistrict;

    /**
     * Các chi nhánh bán loại vé này. Mua vé BẮT BUỘC có branchId nên danh sách
     * này là thứ FE cần để dựng liên kết checkout; rỗng nghĩa là không mua được.
     */
    private List<BranchRef> branches;
    private GroupClassResponse groupClass;

    @Getter
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class BranchRef {
        private Long id;
        private String name;
    }

    public static MarketplaceTicketTypeResponse of(TicketType t) {
        return of(t, null);
    }

    public static MarketplaceTicketTypeResponse of(TicketType t, GroupClassResponse groupClass) {
        BigDecimal surcharge = t.getPtSurchargePerDay() != null
                ? t.getPtSurchargePerDay() : BigDecimal.ZERO;
        int days = t.getDayCount() != null ? t.getDayCount() : 1;

        return MarketplaceTicketTypeResponse.builder()
                .id(t.getId())
                .name(groupClass == null ? t.getName() : groupClass.name())
                .description(t.getDescription())
                .kind(t.getKind())
                .dayCount(t.getDayCount())
                .minutesPerDay(t.getMinutesPerDay())
                .price(groupClass == null ? t.getPrice() : groupClass.price())
                .ptSurchargePerDay(t.getPtSurchargePerDay())
                .priceWithPt(t.getPrice().add(surcharge.multiply(BigDecimal.valueOf(days))))
                .gymId(t.getGymProfile().getId())
                .gymName(t.getGymProfile().getGymName())
                .gymCity(t.getGymProfile().getCity())
                .gymDistrict(t.getGymProfile().getDistrict())
                .groupClass(groupClass)
                .branches(t.getBranches().stream()
                        .filter(link -> link.getGymBranch().isActive())
                        .map(MarketplaceTicketTypeResponse::branchRef)
                        .toList())
                .build();
    }

    private static BranchRef branchRef(TicketTypeBranch link) {
        return BranchRef.builder()
                .id(link.getGymBranch().getId())
                .name(link.getGymBranch().getName())
                .build();
    }
}
