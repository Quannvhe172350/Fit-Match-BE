package com.fitmatch.service;

import com.fitmatch.common.enums.ErrorCode;
import com.fitmatch.common.enums.ReportStatus;
import com.fitmatch.common.enums.ReviewStatus;
import com.fitmatch.dto.review.ModerateReviewRequest;
import com.fitmatch.dto.review.ReportRequest;
import com.fitmatch.dto.review.ReviewResponse;
import com.fitmatch.entity.GymProfile;
import com.fitmatch.entity.PtProfile;
import com.fitmatch.entity.Review;
import com.fitmatch.entity.ReviewReport;
import com.fitmatch.entity.User;
import com.fitmatch.exception.BusinessException;
import com.fitmatch.exception.ResourceNotFoundException;
import com.fitmatch.repository.TicketRepository;
import com.fitmatch.dto.review.TicketReviewRequest;
import com.fitmatch.repository.ReviewReportRepository;
import com.fitmatch.repository.ReviewRepository;
import com.fitmatch.service.impl.ReviewServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReviewServiceImplTest {

    @Mock private ReviewRepository reviewRepository;
    @Mock private ReviewReportRepository reviewReportRepository;
    @Mock private TicketRepository ticketRepository;
    @Mock private com.fitmatch.repository.TrainingSessionRepository trainingSessionRepository;
    @Mock private AuditService auditService;
    @Mock private com.fitmatch.service.support.NotificationDispatcher notificationDispatcher;
    // UC-008: mock refresh denorm rating (no-op trong unit test)
    @Mock private com.fitmatch.service.support.RatingAggregator ratingAggregator;
    // V64: ảnh đính kèm review — file thật nằm trên GCS, ở đây chỉ cần biết
    // ReviewService gọi đúng MediaService với đúng entityType/imageType.
    @Mock private MediaService mediaService;
    @Mock private com.fitmatch.repository.MediaAssetRepository mediaRepository;
    @InjectMocks private ReviewServiceImpl service;

    private com.fitmatch.entity.Ticket usedUpTicket() {
        return com.fitmatch.entity.Ticket.builder().id(10L)
                .customer(User.builder().username("john").build())
                .ticketType(com.fitmatch.entity.TicketType.builder().id(33L).name("Gói").build())
                .gymProfile(GymProfile.builder().id(5L).gymName("Gym A").build())
                .dayCount(10)
                .status(com.fitmatch.common.enums.TicketStatus.USED_UP)
                .build();
    }

    @Test
    void report_duplicateOpen_throws() {
        when(reviewRepository.findById(1L)).thenReturn(Optional.of(Review.builder().id(1L).build()));
        when(reviewReportRepository.existsByReview_IdAndCreatedByAndStatus(1L, "bob", ReportStatus.OPEN))
                .thenReturn(true);

        assertThatThrownBy(() -> service.report("bob", 1L, new ReportRequest("spam")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
    }

    /** Nút "Báo cáo vi phạm" đổi thành "Đã báo cáo" thay vì để người dùng gửi rồi nhận 409. */
    @Test
    void visibleForPt_marksReviewsTheViewerAlreadyReported() {
        Review r1 = Review.builder().id(1L).status(ReviewStatus.VISIBLE)
                .customer(User.builder().username("john").build())
                .gymProfile(GymProfile.builder().id(5L).gymName("Gym A").build()).rating(4).build();
        Review r2 = Review.builder().id(2L).status(ReviewStatus.VISIBLE)
                .customer(User.builder().username("john").build())
                .gymProfile(GymProfile.builder().id(5L).gymName("Gym A").build()).rating(2).build();
        var pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        when(reviewRepository.findByPtProfile_IdAndStatusOrderByIdDesc(7L, ReviewStatus.VISIBLE, pageable))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of(r1, r2), pageable, 2));
        when(mediaService.listForEntities(any(), any(), any())).thenReturn(java.util.Map.of());
        when(reviewReportRepository.findReviewIdsReportedBy("bob", ReportStatus.OPEN, java.util.List.of(1L, 2L)))
                .thenReturn(java.util.Set.of(2L));

        var content = service.visibleForPt(7L, "bob", pageable).getContent();

        assertThat(content).extracting(ReviewResponse::isReportedByMe).containsExactly(false, true);
    }

    @Test
    void visibleForPt_guest_neverQueriesReports() {
        var pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        when(reviewRepository.findByPtProfile_IdAndStatusOrderByIdDesc(7L, ReviewStatus.VISIBLE, pageable))
                .thenReturn(org.springframework.data.domain.Page.empty(pageable));
        when(mediaService.listForEntities(any(), any(), any())).thenReturn(java.util.Map.of());

        service.visibleForPt(7L, null, pageable);

        verify(reviewReportRepository, never()).findReviewIdsReportedBy(any(), any(), any());
    }

    @Test
    void moderate_setsStatusAndAudits() {
        Review review = Review.builder().id(1L).status(ReviewStatus.VISIBLE)
                .ticket(usedUpTicket())
                .customer(User.builder().username("john").build())
                .gymProfile(GymProfile.builder().id(5L).gymName("Gym A").build())
                .rating(1).build();
        when(reviewRepository.findById(1L)).thenReturn(Optional.of(review));

        ReviewResponse res = service.moderate("mod", 1L,
                new ModerateReviewRequest(ReviewStatus.HIDDEN, "offensive"));

        assertThat(res.getStatus()).isEqualTo(ReviewStatus.HIDDEN);
        assertThat(review.getStatus()).isEqualTo(ReviewStatus.HIDDEN);
        verify(auditService).record(any(), any(), any(), any());
    }

    @Test
    void delete_withReports_softRemovesInsteadOfHardDelete() {
        // P0-0.4: review đang bị report -> soft-delete (REMOVED), KHÔNG hard-delete (tránh vi phạm FK).
        Review review = Review.builder().id(1L).status(ReviewStatus.VISIBLE)
                .customer(User.builder().username("john").build())
                .ticket(usedUpTicket()).rating(3).build();
        when(reviewRepository.findByIdAndCustomer_Username(1L, "john")).thenReturn(Optional.of(review));
        when(reviewReportRepository.existsByReview_Id(1L)).thenReturn(true);

        service.delete("john", 1L);

        assertThat(review.getStatus()).isEqualTo(ReviewStatus.REMOVED);
        verify(reviewRepository, never()).delete(any());
    }

    @Test
    void delete_withoutReports_hardDeletes() {
        Review review = Review.builder().id(1L).status(ReviewStatus.VISIBLE)
                .customer(User.builder().username("john").build())
                .ticket(usedUpTicket()).rating(3).build();
        when(reviewRepository.findByIdAndCustomer_Username(1L, "john")).thenReturn(Optional.of(review));
        when(reviewReportRepository.existsByReview_Id(1L)).thenReturn(false);

        service.delete("john", 1L);

        verify(reviewRepository).delete(review);
    }

    @Test
    void moderate_removedReview_throws() {
        // P2-B9: REMOVED là trạng thái cuối — không cho kiểm duyệt đưa ngược lại.
        Review review = Review.builder().id(1L).status(ReviewStatus.REMOVED)
                .ticket(usedUpTicket())
                .customer(User.builder().username("john").build())
                .gymProfile(GymProfile.builder().id(5L).gymName("Gym A").build())
                .rating(1).build();
        when(reviewRepository.findById(1L)).thenReturn(Optional.of(review));

        assertThatThrownBy(() -> service.moderate("mod", 1L,
                new ModerateReviewRequest(ReviewStatus.VISIBLE, "restore")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_STATE);
        assertThat(review.getStatus()).isEqualTo(ReviewStatus.REMOVED);
    }

    // ---------------- V64: ảnh đính kèm đánh giá ----------------

    @Test
    void reviewGym_withImages_attachesThemToTheReview() {
        when(ticketRepository.findByIdAndCustomer_Username(10L, "john"))
                .thenReturn(Optional.of(usedUpTicket()));
        when(reviewRepository.existsByTicket_Id(10L)).thenReturn(false);
        when(reviewRepository.save(any(Review.class))).thenAnswer(inv -> {
            Review r = inv.getArgument(0);
            r.setId(77L);
            return r;
        });

        service.reviewGym("john", 10L, TicketReviewRequest.builder()
                .rating(5).comment("great").mediaIds(java.util.List.of(3L, 4L)).build());

        // Ảnh phải được gắn vào ĐÚNG review vừa tạo, dưới tên người gửi đánh giá —
        // đây là chốt chặn ngăn mượn ảnh của người khác.
        verify(mediaService).attach("john", com.fitmatch.common.enums.MediaEntityType.REVIEW, 77L,
                com.fitmatch.common.enums.MediaImageType.REVIEW_IMAGE, java.util.List.of(3L, 4L));
    }

    @Test
    void reviewGym_withoutImages_doesNotTouchMedia() {
        when(ticketRepository.findByIdAndCustomer_Username(10L, "john"))
                .thenReturn(Optional.of(usedUpTicket()));
        when(reviewRepository.existsByTicket_Id(10L)).thenReturn(false);
        when(reviewRepository.save(any(Review.class))).thenAnswer(inv -> inv.getArgument(0));

        service.reviewGym("john", 10L, TicketReviewRequest.builder()
                .rating(5).comment("great").build());

        verify(mediaService, never()).attach(any(), any(), any(), any(), any());
    }

    @Test
    void update_removingAnImage_deletesItFromStorage() {
        // mediaIds là trạng thái CUỐI CÙNG: ảnh không còn trong danh sách bị xoá hẳn.
        Review review = Review.builder().id(1L).status(ReviewStatus.VISIBLE)
                .customer(User.builder().username("john").build())
                .ticket(usedUpTicket())
                .gymProfile(GymProfile.builder().id(5L).gymName("Gym A").build())
                .rating(3).build();
        when(reviewRepository.findByIdAndCustomer_Username(1L, "john")).thenReturn(Optional.of(review));
        when(mediaRepository.findByEntityTypeAndEntityIdAndImageTypeOrderBySortOrderAscIdAsc(
                com.fitmatch.common.enums.MediaEntityType.REVIEW, 1L,
                com.fitmatch.common.enums.MediaImageType.REVIEW_IMAGE))
                .thenReturn(java.util.List.of(
                        com.fitmatch.entity.MediaAsset.builder().id(8L).build(),
                        com.fitmatch.entity.MediaAsset.builder().id(9L).build()));

        service.update("john", 1L, TicketReviewRequest.builder()
                .rating(4).comment("edited").mediaIds(java.util.List.of(9L)).build());

        verify(mediaService).delete("john", 8L);
        verify(mediaService, never()).delete("john", 9L);
    }

    @Test
    void delete_withoutReports_alsoRemovesAttachedImages() {
        // Xoá hẳn review mà giữ ảnh lại = file mồ côi trên GCS, trả tiền lưu trữ mãi.
        Review review = Review.builder().id(1L).status(ReviewStatus.VISIBLE)
                .customer(User.builder().username("john").build())
                .ticket(usedUpTicket()).rating(3).build();
        when(reviewRepository.findByIdAndCustomer_Username(1L, "john")).thenReturn(Optional.of(review));
        when(reviewReportRepository.existsByReview_Id(1L)).thenReturn(false);

        service.delete("john", 1L);

        verify(mediaService).deleteAllForEntity(com.fitmatch.common.enums.MediaEntityType.REVIEW, 1L);
    }

    @Test
    void gymRatingSummary_returnsAverageAndDistribution() {
        when(ratingAggregator.forGym(5L)).thenReturn(
                new com.fitmatch.service.support.RatingAggregator.Rating(
                        new java.math.BigDecimal("4.3"), 10L));
        when(ratingAggregator.distributionForGym(5L))
                .thenReturn(java.util.Map.of(5, 6L, 4, 2L, 3, 1L, 1, 1L));

        var summary = service.gymRatingSummary(5L);

        assertThat(summary.getAverageRating()).isEqualByComparingTo("4.3");
        assertThat(summary.getTotalReviews()).isEqualTo(10L);
        assertThat(summary.getRating5Count()).isEqualTo(6L);
        assertThat(summary.getRating4Count()).isEqualTo(2L);
        // Mức sao không ai chấm phải là 0, không phải null/lỗi.
        assertThat(summary.getRating2Count()).isZero();
    }

    @Test
    void resolveReport_openReport_marksResolved() {
        ReviewReport report = ReviewReport.builder().id(2L).status(ReportStatus.OPEN)
                .reason("spam")
                .review(Review.builder().id(1L).ticket(usedUpTicket())
                        .customer(User.builder().username("john").build())
                        .gymProfile(GymProfile.builder().id(5L).gymName("Gym A").build())
                        .rating(1).build())
                .build();
        when(reviewReportRepository.findById(2L)).thenReturn(Optional.of(report));

        var res = service.resolveReport("mod", 2L, false, "handled");

        assertThat(res.getStatus()).isEqualTo(ReportStatus.RESOLVED);
    }

    @Test
    void reviewsForModeration_nullStatus_queriesAllReviews() {
        var pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        Review r = Review.builder().id(1L).status(ReviewStatus.VISIBLE)
                .customer(User.builder().username("john").build())
                .gymProfile(GymProfile.builder().id(5L).gymName("Gym A").build())
                .rating(5).build();
        when(reviewRepository.findAllByOrderByIdDesc(pageable))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of(r), pageable, 1));
        when(mediaService.listForEntities(any(), any(), any())).thenReturn(java.util.Map.of());

        var page = service.reviewsForModeration(null, pageable);

        assertThat(page.getContent()).hasSize(1);
        assertThat(page.getContent().get(0).getStatus()).isEqualTo(ReviewStatus.VISIBLE);
        verify(reviewRepository).findAllByOrderByIdDesc(pageable);
        verify(reviewRepository, never()).findByStatusOrderByIdDesc(any(), any());
    }

    @Test
    void reviewsForModeration_withStatus_filtersByStatus() {
        var pageable = org.springframework.data.domain.PageRequest.of(0, 20);
        Review r = Review.builder().id(2L).status(ReviewStatus.HIDDEN)
                .customer(User.builder().username("john").build())
                .gymProfile(GymProfile.builder().id(5L).gymName("Gym A").build())
                .rating(2).build();
        when(reviewRepository.findByStatusOrderByIdDesc(ReviewStatus.HIDDEN, pageable))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(java.util.List.of(r), pageable, 1));
        when(mediaService.listForEntities(any(), any(), any())).thenReturn(java.util.Map.of());

        var page = service.reviewsForModeration(ReviewStatus.HIDDEN, pageable);

        assertThat(page.getContent()).hasSize(1);
        assertThat(page.getContent().get(0).getStatus()).isEqualTo(ReviewStatus.HIDDEN);
        verify(reviewRepository).findByStatusOrderByIdDesc(ReviewStatus.HIDDEN, pageable);
        verify(reviewRepository, never()).findAllByOrderByIdDesc(any());
    }
}
