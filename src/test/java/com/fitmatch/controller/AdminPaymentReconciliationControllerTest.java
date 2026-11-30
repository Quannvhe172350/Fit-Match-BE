package com.fitmatch.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitmatch.common.enums.ReconStatus;
import com.fitmatch.common.response.PageResponse;
import com.fitmatch.dto.payment.PaymentTransactionResponse;
import com.fitmatch.exception.GlobalExceptionHandler;
import com.fitmatch.service.PaymentReconciliationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Đối soát thủ công (UC-053/056) — kiểm ở tầng BINDING, không phải tầng service.
 *
 * <p>Vì sao cần: {@code PaymentReconciliationServiceImplTest} gọi thẳng
 * {@code applyToTicket(7L, 1L, ...)} nên nó đúng dù tên trường JSON là gì. Và
 * đó chính là chỗ đã hỏng thật: FE gửi {@code {"ticketId": …}} trong khi
 * {@code ReconciliationApplyRequest} còn khai {@code bookingId} kèm
 * {@code @NotNull} ⇒ Jackson bind vào null ⇒ endpoint trả 400 cho MỌI lần gọi.
 * Toàn bộ test service vẫn xanh suốt thời gian đó.
 *
 * <p>Dùng standalone MockMvc thay vì {@code @WebMvcTest}: không cần Spring
 * context nên chạy trong {@code mvn test} thường, không phụ thuộc DB. Đánh đổi
 * là không kiểm được {@code @PreAuthorize} — phân quyền không phải thứ test này
 * canh, hợp đồng JSON mới là.
 */
@ExtendWith(MockitoExtension.class)
class AdminPaymentReconciliationControllerTest {

    private static final String BASE_URL = "/api/admin/payments/reconciliation";
    private static final String URL = BASE_URL + "/7/apply";
    private static final String RESOLVE_URL = BASE_URL + "/7/resolve";

    @Mock private PaymentReconciliationService reconciliationService;

    private MockMvc mvc;
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders
                .standaloneSetup(new AdminPaymentReconciliationController(reconciliationService))
                .defaultRequest(post(URL).accept("application/json"))
                // Không gắn advice thì lỗi validation ra 400 rỗng của Spring,
                // không phải body ErrorResponse thật mà FE đang đọc.
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(
                        new AuthenticationPrincipalArgumentResolver(),
                        new PageableHandlerMethodArgumentResolver())
                .build();

        UserDetails actor = User.withUsername("finance1").password("x").roles("FINANCE_ADMIN").build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(actor, null, actor.getAuthorities()));
    }

    @Test
    void apply_bindsTicketIdAndPassesItThrough() throws Exception {
        when(reconciliationService.applyToTicket(eq(7L), eq(42L), anyBoolean(), any(), eq("finance1")))
                .thenReturn(PaymentTransactionResponse.builder().id(7L).ticketId(42L).build());

        mvc.perform(post(URL)
                        .contentType("application/json")
                        .content(json.writeValueAsString(java.util.Map.of(
                                "ticketId", 42,
                                "allowAmountMismatch", false,
                                "note", "khách CK sai nội dung"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ticketId").value(42));

        // Kiểm đúng giá trị chứ không chỉ "có gọi": nhầm vé nghĩa là gắn tiền
        // của khách này vào vé của khách khác.
        verify(reconciliationService).applyToTicket(
                7L, 42L, false, "khách CK sai nội dung", "finance1");
    }

    @Test
    void apply_rejectsLegacyBookingIdPayload() throws Exception {
        // Client cũ (hoặc ai đó chép lại DTO đã xoá) gửi bookingId. Trường này
        // không còn tồn tại nên ticketId là null ⇒ PHẢI 400. Điều tuyệt đối
        // không được xảy ra: âm thầm đi tiếp với ticketId null.
        mvc.perform(post(URL)
                        .contentType("application/json")
                        .content(json.writeValueAsString(java.util.Map.of(
                                "bookingId", 42,
                                "allowAmountMismatch", false))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("ticketId")));

        verify(reconciliationService, never())
                .applyToTicket(any(), any(), anyBoolean(), any(), any());
    }

    @Test
    void apply_rejectsMissingTicketId() throws Exception {
        for (String body : List.of("{}", "{\"allowAmountMismatch\":true,\"note\":\"x\"}")) {
            mvc.perform(post(URL).contentType("application/json").content(body))
                    .andExpect(status().isBadRequest());
        }
        verify(reconciliationService, never())
                .applyToTicket(any(), any(), anyBoolean(), any(), any());
    }

    @Test
    void list_defaultsReconStatusToNeedsReview() throws Exception {
        when(reconciliationService.list(eq(ReconStatus.NEEDS_REVIEW), isNull(), any(Pageable.class)))
                .thenReturn(PageResponse.<PaymentTransactionResponse>builder().content(List.of()).build());

        mvc.perform(get(BASE_URL).accept("application/json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        verify(reconciliationService).list(eq(ReconStatus.NEEDS_REVIEW), isNull(), any(Pageable.class));
    }

    @Test
    void list_emptyFallsBackToNeedsReviewAndAllPassesNullFilter() throws Exception {
        var emptyPage = PageResponse.<PaymentTransactionResponse>builder().content(List.of()).build();
        when(reconciliationService.list(eq(ReconStatus.NEEDS_REVIEW), isNull(), any(Pageable.class)))
                .thenReturn(emptyPage);
        when(reconciliationService.list(isNull(), isNull(), any(Pageable.class)))
                .thenReturn(emptyPage);

        mvc.perform(get(BASE_URL).param("reconStatus", "").accept("application/json"))
                .andExpect(status().isOk());
        mvc.perform(get(BASE_URL).param("reconStatus", "ALL").accept("application/json"))
                .andExpect(status().isOk());

        verify(reconciliationService).list(eq(ReconStatus.NEEDS_REVIEW), isNull(), any(Pageable.class));
        verify(reconciliationService).list(isNull(), isNull(), any(Pageable.class));
    }

    @Test
    void list_invalidReconStatusReturns400() throws Exception {
        mvc.perform(get(BASE_URL).param("reconStatus", "BOGUS").accept("application/json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        verify(reconciliationService, never()).list(any(), any(), any());
    }

    @Test
    void resolve_bindsResolutionAndNote() throws Exception {
        when(reconciliationService.resolve(eq(7L), eq(ReconStatus.RESOLVED_REFUNDED), eq("Đã hoàn trả"), eq("finance1")))
                .thenReturn(PaymentTransactionResponse.builder()
                        .id(7L).reconStatus(ReconStatus.RESOLVED_REFUNDED).build());

        mvc.perform(post(RESOLVE_URL)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "resolution", "RESOLVED_REFUNDED",
                                "note", "Đã hoàn trả"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reconStatus").value("RESOLVED_REFUNDED"));

        verify(reconciliationService).resolve(7L, ReconStatus.RESOLVED_REFUNDED, "Đã hoàn trả", "finance1");
    }

    @Test
    void resolve_rejectsMissingNoteOrResolution() throws Exception {
        for (String body : List.of("{\"resolution\":\"RESOLVED_IGNORED\"}", "{\"note\":\"ok\"}")) {
            mvc.perform(post(RESOLVE_URL).contentType("application/json").content(body))
                    .andExpect(status().isBadRequest());
        }
        verify(reconciliationService, never()).resolve(any(), any(), any(), any());
    }
}
