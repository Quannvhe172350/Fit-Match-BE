package com.fitmatch.service;

import com.fitmatch.common.enums.TicketStatus;
import com.fitmatch.common.enums.PaymentStatus;
import com.fitmatch.common.enums.PaymentTxnAnomaly;
import com.fitmatch.common.enums.ReconStatus;
import com.fitmatch.dto.payment.CassoWebhookRequest;
import com.fitmatch.entity.Ticket;
import com.fitmatch.entity.PaymentOrder;
import com.fitmatch.entity.PaymentTransaction;
import com.fitmatch.common.enums.PaymentTxnDirection;
import com.fitmatch.common.enums.WithdrawalStatus;
import com.fitmatch.entity.WithdrawalRequest;
import com.fitmatch.repository.PaymentOrderRepository;
import com.fitmatch.repository.PaymentTransactionRepository;
import com.fitmatch.repository.WithdrawalRequestRepository;
import com.fitmatch.service.impl.PaymentWebhookServiceImpl;
import com.fitmatch.service.support.TicketPaymentHandler;
import com.fitmatch.service.support.NotificationDispatcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Phủ điểm vào tiền quan trọng nhất (UC-053) mà audit ghi nhận đang 0 test:
 * idempotency theo external_id, không khớp, thiếu tiền, đơn hết hạn/không PENDING,
 * và happy path xác nhận + hold.
 */
@ExtendWith(MockitoExtension.class)
class PaymentWebhookServiceImplTest {

    @Mock private PaymentTransactionRepository paymentTransactionRepository;
    @Mock private PaymentOrderRepository paymentOrderRepository;
    @Mock private GroupClassService groupClasses;
    @Mock private WithdrawalRequestRepository withdrawalRequestRepository;
    @Mock private TicketPaymentHandler ticketPaymentHandler;
    @Mock private WithdrawalService withdrawalService;
    @Mock private TransactionTemplate transactionTemplate;
    // Thiếu mock này thì paymentFailed(...) ném NPE, bị per-item try/catch nuốt —
    // các case thiếu tiền/hết hạn trước đây "pass" mà không thực sự chạy hết luồng.
    @Mock private NotificationDispatcher notificationDispatcher;
    @Mock private SessionPtAddonService addonService;
    @Mock private jakarta.persistence.EntityManager entityManager;
    @InjectMocks private PaymentWebhookServiceImpl service;

    @Captor private ArgumentCaptor<PaymentTransaction> txnCaptor;

    @BeforeEach
    void runCallbackInline() {
        var manager = mock(org.springframework.transaction.PlatformTransactionManager.class);
        when(transactionTemplate.getTransactionManager()).thenReturn(manager);
        when(manager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
    }

    private CassoWebhookRequest oneItem(String id, BigDecimal amount, String desc) {
        return CassoWebhookRequest.builder()
                .data(List.of(CassoWebhookRequest.Item.builder()
                        .id(id).amount(amount).description(desc).build()))
                .build();
    }

    private PaymentOrder order(PaymentStatus status, BigDecimal amount,
                               LocalDateTime expiresAt, TicketStatus ticketStatus) {
        return PaymentOrder.builder()
                .id(5L).refCode("FM10ABCDEF").amount(amount).status(status).expiresAt(expiresAt)
                .ticket(Ticket.builder().id(1L).status(ticketStatus)
                        .customer(com.fitmatch.entity.User.builder().id(9L).username("customer1").build())
                        .ticketType(com.fitmatch.entity.TicketType.builder().id(33L).name("Gói").build())
                        .build())
                .build();
    }

    @Test
    void incompleteBatchRequestsRetryAndContinuesProcessingRemainingItems() {
        when(paymentTransactionRepository.existsByExternalId("failed"))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("Test database failure"));
        var batch = CassoWebhookRequest.builder()
                .data(List.of(
                        CassoWebhookRequest.Item.builder().id("failed").build(),
                        CassoWebhookRequest.Item.builder().id("recorded").amount(BigDecimal.ONE).build()))
                .build();

        assertThatThrownBy(() -> service.processCasso(batch))
                .isInstanceOfSatisfying(com.fitmatch.exception.BusinessException.class,
                        error -> assertThat(error.getErrorCode())
                                .isEqualTo(com.fitmatch.common.enums.ErrorCode.PAYMENT_WEBHOOK_RETRY));
        assertThat(savedTxn().getExternalId()).isEqualTo("recorded");
    }

    @Test
    void alreadyProcessed_idempotentSkip() {
        when(paymentTransactionRepository.existsByExternalId("casso-1")).thenReturn(true);

        int matched = service.processCasso(oneItem("casso-1", new BigDecimal("100000"), "FM10ABCDEF"));

        assertThat(matched).isZero();
        verify(paymentOrderRepository, never()).findByRefCode(anyString());
        verify(paymentTransactionRepository, never()).save(any());
    }

    /** Giao dịch đã lưu — dùng để soi kết quả phân loại đối soát (UC-053). */
    private PaymentTransaction savedTxn() {
        verify(paymentTransactionRepository).save(txnCaptor.capture());
        return txnCaptor.getValue();
    }

    @Test
    void unmatchedRef_recordedButNotConfirmed() {
        when(paymentTransactionRepository.existsByExternalId("casso-2")).thenReturn(false);

        int matched = service.processCasso(oneItem("casso-2", new BigDecimal("100000"), "no ref here"));

        assertThat(matched).isZero();
        verify(ticketPaymentHandler, never()).onPaymentConfirmed(any(), any(), anyString());
        // Tiền vào không khớp phải vào hàng đợi đối soát, không được chỉ nằm ở log.
        PaymentTransaction txn = savedTxn();
        assertThat(txn.getAnomaly()).isEqualTo(PaymentTxnAnomaly.UNMATCHED);
        assertThat(txn.getReconStatus()).isEqualTo(ReconStatus.NEEDS_REVIEW);
        assertThat(txn.getPaymentOrder()).isNull();
    }

    @Test
    void amountShort_notConfirmedAndQueued() {
        when(paymentTransactionRepository.existsByExternalId("casso-3")).thenReturn(false);
        PaymentOrder o = order(PaymentStatus.PENDING, new BigDecimal("100000"),
                LocalDateTime.now().plusHours(1), TicketStatus.PENDING_PAYMENT);
        when(paymentOrderRepository.findByRefCode("FM10ABCDEF")).thenReturn(Optional.of(o));

        int matched = service.processCasso(oneItem("casso-3", new BigDecimal("50000"), "FM10ABCDEF"));

        assertThat(matched).isZero();
        assertThat(o.getStatus()).isEqualTo(PaymentStatus.PENDING);
        verify(ticketPaymentHandler, never()).onPaymentConfirmed(any(), any(), anyString());
        assertThat(savedTxn().getAnomaly()).isEqualTo(PaymentTxnAnomaly.UNDERPAID);
        verify(notificationDispatcher).ticketPaymentFailed(eq(o.getTicket()), anyString());
    }

    @Test
    void orderExpired_markedExpiredNotConfirmed() {
        when(paymentTransactionRepository.existsByExternalId("casso-4")).thenReturn(false);
        PaymentOrder o = order(PaymentStatus.PENDING, new BigDecimal("100000"),
                LocalDateTime.now().minusMinutes(1), TicketStatus.PENDING_PAYMENT);
        when(paymentOrderRepository.findByRefCode("FM10ABCDEF")).thenReturn(Optional.of(o));

        int matched = service.processCasso(oneItem("casso-4", new BigDecimal("100000"), "FM10ABCDEF"));

        assertThat(matched).isZero();
        assertThat(o.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
        verify(ticketPaymentHandler, never()).onPaymentConfirmed(any(), any(), anyString());
        assertThat(savedTxn().getAnomaly()).isEqualTo(PaymentTxnAnomaly.LATE_ARRIVAL);
        verify(notificationDispatcher).ticketPaymentFailed(eq(o.getTicket()), anyString());
    }

    @Test
    void orderNotPending_queuedAsDuplicateWithoutNotifying() {
        when(paymentTransactionRepository.existsByExternalId("casso-5")).thenReturn(false);
        PaymentOrder o = order(PaymentStatus.PAID, new BigDecimal("100000"),
                LocalDateTime.now().plusHours(1), TicketStatus.ACTIVE);
        when(paymentOrderRepository.findByRefCode("FM10ABCDEF")).thenReturn(Optional.of(o));

        int matched = service.processCasso(oneItem("casso-5", new BigDecimal("100000"), "FM10ABCDEF"));

        assertThat(matched).isZero();
        verify(ticketPaymentHandler, never()).onPaymentConfirmed(any(), any(), anyString());
        assertThat(savedTxn().getAnomaly()).isEqualTo(PaymentTxnAnomaly.DUPLICATE);
        // Vé của khách đã kích hoạt — không làm khách hoang mang, để Finance đối soát.
        verify(notificationDispatcher, never()).ticketPaymentFailed(any(), anyString());
    }

    @Test
    void happyPath_confirmsAndHoldsFunds() {
        when(paymentTransactionRepository.existsByExternalId("casso-6")).thenReturn(false);
        PaymentOrder o = order(PaymentStatus.PENDING, new BigDecimal("100000"),
                LocalDateTime.now().plusHours(1), TicketStatus.PENDING_PAYMENT);
        when(paymentOrderRepository.findByRefCode("FM10ABCDEF")).thenReturn(Optional.of(o));

        int matched = service.processCasso(oneItem("casso-6", new BigDecimal("100000"), "FM10ABCDEF"));

        assertThat(matched).isEqualTo(1);
        assertThat(o.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(o.getPaidAt()).isNotNull();
        verify(ticketPaymentHandler).onPaymentConfirmed(eq(o.getTicket()),
                eq(new BigDecimal("100000")), eq("casso"));
        PaymentTransaction txn = savedTxn();
        assertThat(txn.getAnomaly()).isNull();
        assertThat(txn.getReconStatus()).isEqualTo(ReconStatus.APPLIED);
    }

    @Test
    void overpaid_confirmsTicketButStillNeedsReview() {
        when(paymentTransactionRepository.existsByExternalId("casso-7")).thenReturn(false);
        PaymentOrder o = order(PaymentStatus.PENDING, new BigDecimal("100000"),
                LocalDateTime.now().plusHours(1), TicketStatus.PENDING_PAYMENT);
        when(paymentOrderRepository.findByRefCode("FM10ABCDEF")).thenReturn(Optional.of(o));

        int matched = service.processCasso(oneItem("casso-7", new BigDecimal("150000"), "FM10ABCDEF"));

        // Khách đã trả đủ (và thừa) -> booking phải đi tiếp, nhưng phần thừa còn nợ khách.
        assertThat(matched).isEqualTo(1);
        assertThat(o.getStatus()).isEqualTo(PaymentStatus.PAID);
        verify(ticketPaymentHandler).onPaymentConfirmed(eq(o.getTicket()),
                eq(new BigDecimal("100000")), eq("casso"));
        PaymentTransaction txn = savedTxn();
        assertThat(txn.getAnomaly()).isEqualTo(PaymentTxnAnomaly.OVERPAID);
        assertThat(txn.getReconStatus()).isEqualTo(ReconStatus.NEEDS_REVIEW);
    }

    // ----- V61: chiều CHI — xác nhận lệnh rút bằng biến động số dư -----

    private WithdrawalRequest withdrawal(WithdrawalStatus status, String amount) {
        return WithdrawalRequest.builder()
                .id(77L).refCode("FMW77ABC123").amount(new BigDecimal(amount)).status(status)
                .build();
    }

    @Test
    void outgoingMatchingApprovedWithdrawal_autoMarksPaid() {
        when(paymentTransactionRepository.existsByExternalId("casso-8")).thenReturn(false);
        WithdrawalRequest wr = withdrawal(WithdrawalStatus.APPROVED, "500000");
        when(withdrawalRequestRepository.findByRefCode("FMW77ABC123")).thenReturn(Optional.of(wr));

        // Casso gửi số tiền ÂM cho giao dịch ghi nợ.
        int matched = service.processCasso(
                oneItem("casso-8", new BigDecimal("-500000"), "CK FMW77ABC123"));

        assertThat(matched).isEqualTo(1);
        verify(withdrawalService).markPaidByReconciliation(77L, "casso-8");
        PaymentTransaction txn = savedTxn();
        assertThat(txn.getDirection()).isEqualTo(PaymentTxnDirection.OUT);
        assertThat(txn.getAnomaly()).isNull();
        assertThat(txn.getReconStatus()).isEqualTo(ReconStatus.APPLIED);
        assertThat(txn.getWithdrawalRequest()).isSameAs(wr);
        // Chiều chi không bao giờ được chạm vào luồng thanh toán booking.
        verify(ticketPaymentHandler, never()).onPaymentConfirmed(any(), any(), anyString());
    }

    @Test
    void outgoingWithWrongAmount_queuedNotAutoPaid() {
        when(paymentTransactionRepository.existsByExternalId("casso-9")).thenReturn(false);
        when(withdrawalRequestRepository.findByRefCode("FMW77ABC123"))
                .thenReturn(Optional.of(withdrawal(WithdrawalStatus.APPROVED, "500000")));

        int matched = service.processCasso(
                oneItem("casso-9", new BigDecimal("-450000"), "CK FMW77ABC123"));

        // Chi sai số tiền là việc không được đoán — người thật phải xem.
        assertThat(matched).isZero();
        verify(withdrawalService, never()).markPaidByReconciliation(any(), anyString());
        assertThat(savedTxn().getAnomaly()).isEqualTo(PaymentTxnAnomaly.PAYOUT_AMOUNT_MISMATCH);
    }

    @Test
    void outgoingForAlreadyPaidWithdrawal_queuedAsStateMismatch() {
        when(paymentTransactionRepository.existsByExternalId("casso-10")).thenReturn(false);
        when(withdrawalRequestRepository.findByRefCode("FMW77ABC123"))
                .thenReturn(Optional.of(withdrawal(WithdrawalStatus.PAID, "500000")));

        int matched = service.processCasso(
                oneItem("casso-10", new BigDecimal("-500000"), "CK FMW77ABC123"));

        assertThat(matched).isZero();
        verify(withdrawalService, never()).markPaidByReconciliation(any(), anyString());
        assertThat(savedTxn().getAnomaly()).isEqualTo(PaymentTxnAnomaly.PAYOUT_STATE_MISMATCH);
    }

    @Test
    void outgoingWithoutPayoutRef_queuedAsPayoutUnmatched() {
        when(paymentTransactionRepository.existsByExternalId("casso-11")).thenReturn(false);

        int matched = service.processCasso(
                oneItem("casso-11", new BigDecimal("-500000"), "thanh toan dich vu"));

        assertThat(matched).isZero();
        // Không được rơi nhầm sang nhánh tiền vào và tra payment_orders.
        verify(paymentOrderRepository, never()).findByRefCode(anyString());
        assertThat(savedTxn().getAnomaly()).isEqualTo(PaymentTxnAnomaly.PAYOUT_UNMATCHED);
    }

    @Test
    void incomingRefPattern_doesNotMatchPayoutRef() {
        // "FM" + chữ số: mã lệnh rút FMW... có 'W' sau FM nên không được lọt vào
        // nhánh tiền vào; ngược lại mã đơn thanh toán không được coi là lệnh rút.
        when(paymentTransactionRepository.existsByExternalId("casso-12")).thenReturn(false);
        when(paymentOrderRepository.findByRefCode("FM10ABCDEF")).thenReturn(Optional.empty());

        service.processCasso(oneItem("casso-12", new BigDecimal("100000"), "FM10ABCDEF"));

        PaymentTransaction txn = savedTxn();
        assertThat(txn.getDirection()).isEqualTo(PaymentTxnDirection.IN);
        assertThat(txn.getRefCode()).isEqualTo("FM10ABCDEF");
        verify(withdrawalRequestRepository, never()).findByRefCode(anyString());
    }

    @Test
    void groupOrder_invalidPaymentHold_marksLateArrivalWithoutConfirming() {
        when(paymentTransactionRepository.existsByExternalId("casso-grp-1")).thenReturn(false);
        PaymentOrder o = order(PaymentStatus.PENDING, new BigDecimal("100000"),
                LocalDateTime.now().plusHours(1), TicketStatus.PENDING_PAYMENT);
        o.getTicket().setGroupClass(com.fitmatch.entity.GroupClass.builder().id(88L).build());
        when(paymentOrderRepository.findByRefCode("FM10ABCDEF")).thenReturn(Optional.of(o));
        when(groupClasses.hasValidPaymentHold(o)).thenReturn(false);

        int matched = service.processCasso(oneItem("casso-grp-1", new BigDecimal("100000"), "FM10ABCDEF"));

        assertThat(matched).isZero();
        assertThat(o.getStatus()).isEqualTo(PaymentStatus.PENDING);
        verify(ticketPaymentHandler, never()).onPaymentConfirmed(any(), any(), anyString());
        assertThat(savedTxn().getAnomaly()).isEqualTo(PaymentTxnAnomaly.LATE_ARRIVAL);
        verify(notificationDispatcher).ticketPaymentFailed(eq(o.getTicket()), anyString());
    }

    @Test
    void ptAddon_applyPaidTrue_confirmsOrderWithoutTicketPaymentHandler() {
        when(paymentTransactionRepository.existsByExternalId("casso-addon-1")).thenReturn(false);
        Ticket ticket = Ticket.builder().id(1L).status(TicketStatus.ACTIVE).build();
        var session = com.fitmatch.entity.TrainingSession.builder().id(16L).ticket(ticket).build();
        var addon = com.fitmatch.entity.SessionPtAddon.builder().id(15L).session(session).build();
        PaymentOrder o = PaymentOrder.builder()
                .id(5L).refCode("FM10ABCDEF").amount(new BigDecimal("100000"))
                .status(PaymentStatus.PENDING).expiresAt(LocalDateTime.now().plusHours(1))
                .ptAddon(addon).build();
        when(paymentOrderRepository.findByRefCode("FM10ABCDEF")).thenReturn(Optional.of(o));
        when(addonService.applyPaid(o)).thenReturn(true);

        int matched = service.processCasso(oneItem("casso-addon-1", new BigDecimal("100000"), "FM10ABCDEF"));

        assertThat(matched).isEqualTo(1);
        assertThat(o.getStatus()).isEqualTo(PaymentStatus.PAID);
        verify(addonService).lockForMutation(session);
        verify(addonService).applyPaid(o);
        verify(ticketPaymentHandler, never()).onPaymentConfirmed(any(), any(), anyString());
        PaymentTransaction txn = savedTxn();
        assertThat(txn.getAnomaly()).isNull();
        assertThat(txn.getReconStatus()).isEqualTo(ReconStatus.APPLIED);
    }

    @Test
    void ptAddon_applyPaidFalse_marksLateArrivalAndNotifiesTicket() {
        when(paymentTransactionRepository.existsByExternalId("casso-addon-2")).thenReturn(false);
        Ticket ticket = Ticket.builder().id(1L).status(TicketStatus.ACTIVE).build();
        var session = com.fitmatch.entity.TrainingSession.builder().id(16L).ticket(ticket).build();
        var addon = com.fitmatch.entity.SessionPtAddon.builder().id(15L).session(session).build();
        PaymentOrder o = PaymentOrder.builder()
                .id(5L).refCode("FM10ABCDEF").amount(new BigDecimal("100000"))
                .status(PaymentStatus.PENDING).expiresAt(LocalDateTime.now().plusHours(1))
                .ptAddon(addon).build();
        when(paymentOrderRepository.findByRefCode("FM10ABCDEF")).thenReturn(Optional.of(o));
        when(addonService.applyPaid(o)).thenReturn(false);

        int matched = service.processCasso(oneItem("casso-addon-2", new BigDecimal("100000"), "FM10ABCDEF"));

        assertThat(matched).isZero();
        assertThat(o.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
        assertThat(savedTxn().getAnomaly()).isEqualTo(PaymentTxnAnomaly.LATE_ARRIVAL);
        verify(notificationDispatcher).ticketPaymentFailed(eq(ticket), anyString());
        verify(ticketPaymentHandler, never()).onPaymentConfirmed(any(), any(), anyString());
    }

    @Test
    void postLockDuplicateExternalId_skipsWithoutDuplicateHold() {
        when(paymentTransactionRepository.existsByExternalId("casso-dup")).thenReturn(false, true);
        PaymentOrder o = order(PaymentStatus.PENDING, new BigDecimal("100000"),
                LocalDateTime.now().plusHours(1), TicketStatus.PENDING_PAYMENT);
        when(paymentOrderRepository.findByRefCode("FM10ABCDEF")).thenReturn(Optional.of(o));

        int matched = service.processCasso(oneItem("casso-dup", new BigDecimal("100000"), "FM10ABCDEF"));

        assertThat(matched).isZero();
        assertThat(o.getStatus()).isEqualTo(PaymentStatus.PENDING);
        verify(paymentTransactionRepository, never()).save(any());
        verify(ticketPaymentHandler, never()).onPaymentConfirmed(any(), any(), anyString());
    }
}
