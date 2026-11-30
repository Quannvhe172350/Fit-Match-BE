package com.fitmatch.common.enums;

/** Trạng thái buổi tập, bao gồm lượt được trả lại do PT hủy để khách đặt bù. */
public enum SessionStatus {

    /** Đã đặt, chưa tới ngày (hoặc đúng ngày hôm nay). */
    SCHEDULED,

    /** PT đã hủy. Khách có thể đặt bù bằng chính lượt này. */
    PT_REBOOK_AVAILABLE,

    /** Gym hủy lịch. Lượt tập được giữ riêng để khách chọn ngày đặt bù. */
    CANCELLED_BY_GYM,

    /** Ngày tập đã trôi qua — do SessionCompletionJob chuyển, không do check-in. */
    DONE,

    /** Bị huỷ kéo theo khi vé bị huỷ / hoàn tiền. */
    CANCELLED,

    /**
     * Khách tự huỷ đúng ngày này (V94) và đã nhận hoàn theo mốc báo trước.
     *
     * <p>Phải TÁCH khỏi {@link #CANCELLED}: ngày bị huỷ kéo theo vé thì vé cũng
     * chết nên trả lại ngày cho vé là vô hại, còn ngày khách tự huỷ thì vé vẫn
     * sống và khách đã cầm tiền của ngày đó — trả lại ngày nữa là trả hai lần
     * cho một ngày. Mọi phép đếm "ngày đã tiêu" đều viết dưới dạng
     * {@code status <> CANCELLED} nên trạng thái riêng này tự động được tính là
     * ĐÃ TIÊU, không phải sửa từng chỗ đếm.
     */
    CANCELLED_BY_CUSTOMER
}
