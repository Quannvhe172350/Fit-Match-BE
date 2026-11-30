package com.fitmatch.repository;

import com.fitmatch.common.enums.PaymentTxnAnomaly;
import com.fitmatch.common.enums.ReconStatus;
import com.fitmatch.entity.PaymentTransaction;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PaymentTransactionRepository extends JpaRepository<PaymentTransaction, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PaymentTransaction> findForUpdateById(Long id);

    /** Idempotency: giao dịch Casso đã xử lý chưa. */
    boolean existsByExternalId(String externalId);
    java.util.Optional<PaymentTransaction> findByExternalId(String externalId);
    boolean existsByPaymentOrder_IdAndReconStatus(Long orderId, ReconStatus status);

    // UC-053 — hàng đợi đối soát. Dùng derived query cho từng tổ hợp filter thay vì
    // một JPQL kiểu "(:p is null or col = :p)": Hibernate suy kiểu tham số enum từ
    // biểu thức so sánh, bind null vào đó là chỗ dễ vỡ không đáng đánh cược.

    Page<PaymentTransaction> findByReconStatus(ReconStatus reconStatus, Pageable pageable);

    /** V94: số giao dịch chưa khớp được vào vé — nguồn của chấm đỏ trên menu admin. */
    long countByReconStatus(ReconStatus reconStatus);

    Page<PaymentTransaction> findByAnomaly(PaymentTxnAnomaly anomaly, Pageable pageable);

    Page<PaymentTransaction> findByReconStatusAndAnomaly(ReconStatus reconStatus,
                                                         PaymentTxnAnomaly anomaly,
                                                         Pageable pageable);

    /**
     * Tổng quan hàng đợi: mỗi dòng là {@code [anomaly, số giao dịch, tổng tiền]}
     * của các giao dịch ở trạng thái truyền vào — dùng cho thẻ thống kê màn đối soát.
     */
    @Query("""
            select t.anomaly, count(t), coalesce(sum(t.amount), 0)
            from PaymentTransaction t
            where t.reconStatus = :reconStatus
            group by t.anomaly
            """)
    List<Object[]> summarizeByAnomaly(@Param("reconStatus") ReconStatus reconStatus);
}
