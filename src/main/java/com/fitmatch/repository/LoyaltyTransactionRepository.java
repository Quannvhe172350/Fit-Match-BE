package com.fitmatch.repository;

import com.fitmatch.entity.LoyaltyTransaction;
import com.fitmatch.common.enums.LoyaltyTxnType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface LoyaltyTransactionRepository extends JpaRepository<LoyaltyTransaction, Long> {

    java.util.List<LoyaltyTransaction> findByTicketIdAndType(Long ticketId, LoyaltyTxnType type);

    Page<LoyaltyTransaction> findByAccount_IdOrderByIdDesc(Long accountId, Pageable pageable);
}
