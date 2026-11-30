package com.fitmatch.common.enums;

/** Trạng thái xử lý quyền lợi của khách sau khi PT hủy ca. */
public enum PtCancellationStatus {

    /** Đang chờ khách chọn: đổi PT khác hay nhận hoàn phụ phí PT của ngày đó. */
    PENDING_CUSTOMER,

    /** Lượt PT đã được trả vào vé để khách đặt bù. */
    CREDIT_RESTORED,

    /** Khách đã chọn PT thay thế — không phát sinh hoàn tiền. */
    REPLACED,

    /**
     * Đã hoàn phụ phí PT của đúng ngày đó vào ví khách. Do khách tự chọn, hoặc
     * do job tự chốt khi tới ngày tập mà khách chưa quyết — khách không được
     * thiệt chỉ vì quên thao tác.
     */
    REFUNDED
}
