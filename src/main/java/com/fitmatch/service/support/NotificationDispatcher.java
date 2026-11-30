package com.fitmatch.service.support;

import com.fitmatch.common.enums.NotificationCategory;
import com.fitmatch.entity.Dispute;
import com.fitmatch.entity.GymProfile;
import com.fitmatch.entity.PtCertification;
import com.fitmatch.entity.PtLeaveRequest;
import com.fitmatch.entity.Review;
import com.fitmatch.entity.Ticket;
import com.fitmatch.entity.TrainingSession;
import com.fitmatch.entity.User;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;

import static com.fitmatch.service.support.NotificationFormat.date;
import static com.fitmatch.service.support.NotificationFormat.dateOf;
import static com.fitmatch.service.support.NotificationFormat.money;
import static com.fitmatch.service.support.NotificationFormat.percent;
import static com.fitmatch.service.support.NotificationFormat.time;

/**
 * Sinh thông báo chuẩn hoá theo sự kiện (UC-075) và giải quyết người nhận từ
  * vé/buổi tập/tranh chấp/đánh giá. Publish {@link NotificationEvent} để gửi SAU KHI giao
 * dịch nghiệp vụ commit (tránh "thông báo ma" khi rollback) — xem
 * {@link NotificationEventListener}. Mọi lỗi gửi được nuốt ở tầng NotificationService.
 *
 * <p>{@code link} là ĐƯỜNG DẪN CỦA FE, không phải endpoint API: hộp thư render
 * thẳng {@code <Link href={item.link}>}, nên một đường dẫn không có trang là một
 * cú 404 giáng vào người vừa nhận thông báo. Mô hình vé đã xoá các route
 * {@code /tickets/*}, {@code /sessions/*}, {@code /gym/tickets},
 * {@code /gym/profile}, {@code /gym/leave-requests} nhưng thông báo vẫn trỏ vào
 * đó. Thêm hay sửa link ở đây thì phải đối chiếu route thật trong
 * {@code Fit-Match-FE/src/app}; NotificationDispatcherLinkTest canh phần này.
 *
 * UC-075 (V52): mỗi sự kiện có CODE khớp bảng notification_templates — admin chỉnh
 * title/body qua /api/admin/notification-templates; văn bản trong code là mặc định
 * (fallback khi template tắt/thiếu). Đổi placeholder ở đây thì cập nhật cột
 * placeholders trong migration seed cho khớp.
 */
@Component
@RequiredArgsConstructor
public class NotificationDispatcher {

    private final ApplicationEventPublisher eventPublisher;
    private final NotificationTemplateResolver templateResolver;

    /**
     * Đưa yêu cầu gửi vào hàng đợi AFTER_COMMIT. Lấy username NGAY (trong giao
     * dịch, session còn mở -> lazy-safe) rồi mang theo trong event.
     */
    private void dispatch(String code, User user, NotificationCategory category,
                          String defaultTitle, String defaultBody, String link,
                          Map<String, String> vars) {
        if (user == null) return;
        var rendered = templateResolver.render(code, defaultTitle, defaultBody, vars);
        eventPublisher.publishEvent(new NotificationEvent(
                user.getUsername(), category, rendered.title(), rendered.body(), link));
    }

    private static String s(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    public void ptCertificationSubmitted(PtCertification certificate) {
        var trainer = certificate.getPtProfile();
        String name = trainer.getDisplayName();
        dispatch("PT_CERTIFICATION_SUBMITTED", trainer.getGymProfile().getUser(), NotificationCategory.WORKFORCE,
                "Chứng chỉ PT chờ duyệt",
                name + " đã gửi chứng chỉ “" + certificate.getName() + "”.",
                "/gym/pts#pending-certifications",
                Map.of("ptName", s(name), "certificationName", s(certificate.getName())));
    }

    public void ptCertificationDecided(PtCertification certificate, boolean approved) {
        dispatch("PT_CERTIFICATION_DECIDED", certificate.getPtProfile().getUser(), NotificationCategory.WORKFORCE,
                approved ? "Chứng chỉ đã được duyệt" : "Chứng chỉ bị từ chối",
                "Phòng gym đã " + (approved ? "duyệt" : "từ chối") + " chứng chỉ “" + certificate.getName() + "”.",
                "/trainer",
                Map.of("certificationName", s(certificate.getName()), "approved", s(approved)));
    }

    /**
     * UC-062: kết quả xử lý yêu cầu rút tiền — chủ ví không còn phải tự vào kiểm tra.
     * V61: {@code link} do bên gọi truyền vì trang xem lệnh rút khác nhau theo
     * loại chủ ví (gym / PT / khách hàng); trước đây hằng số "/gym/withdrawals"
     * còn trỏ vào một route không tồn tại.
     */
    public void withdrawalDecided(User owner, Long withdrawalId, String decision, String detail, String link) {
        dispatch("WITHDRAWAL_DECIDED", owner, NotificationCategory.PAYMENT,
                "Yêu cầu rút tiền #" + withdrawalId + " " + decision,
                detail,
                link,
                Map.of("withdrawalId", s(withdrawalId), "decision", s(decision), "detail", s(detail)));
    }

    /** V61: khách hàng nhận tiền hoàn vào ví thay vì chờ chuyển khoản tay. */
    public void refundCreditedToWallet(User customer, java.math.BigDecimal amount, Long ticketId) {
        dispatch("REFUND_CREDITED_TO_WALLET", customer, NotificationCategory.PAYMENT,
                "Đã hoàn " + amount + " đ vào ví",
                "Tiền hoàn của vé #" + ticketId + " đã vào ví của bạn — "
                        + "có thể tạo lệnh rút về tài khoản ngân hàng bất cứ lúc nào.",
                "/profile/wallet",
                Map.of("amount", money(amount), "ticketId", s(ticketId)));
    }

    // ----- Gym verification (UC-013/014) -----

    /** UC-013/014: thông báo cho Gym Operator kết quả duyệt/đình chỉ hồ sơ. */
    public void gymVerificationDecided(GymProfile profile, String decision, String note) {
        if (profile == null) return;
        dispatch("GYM_VERIFICATION_DECIDED", profile.getUser(), NotificationCategory.ACCOUNT,
                "Kết quả duyệt hồ sơ phòng gym",
                "Hồ sơ phòng gym của bạn: " + decision
                        + (note != null && !note.isBlank() ? " — " + note : "") + ".",
                "/gym/verification",
                Map.of("decision", s(decision), "note", s(note)));
    }

    /**
     * Bug S2-01: Admin thấy địa chỉ gym không đúng chuẩn (thiếu quận/huyện, gõ tắt,
     * không geocode được) và yêu cầu gym xác minh lại. Gym vẫn hoạt động — đây là
     * lời nhắc, không phải đình chỉ.
     */
    public void gymAddressRecheckRequested(GymProfile profile, String note) {
        if (profile == null) return;
        dispatch("GYM_ADDRESS_RECHECK", profile.getUser(), NotificationCategory.ACCOUNT,
                "Cần xác minh lại địa chỉ phòng gym",
                "Địa chỉ \"" + s(profile.getAddress()) + "\" chưa đạt chuẩn"
                        + (note != null && !note.isBlank() ? ": " + note : "")
                        + ". Vui lòng cập nhật lại địa chỉ (chọn từ gợi ý bản đồ) để khách tìm đúng phòng gym.",
                "/gym/settings",
                Map.of("address", s(profile.getAddress()), "note", s(note)));
    }

    // ----- Review (UC-069/071) -----

    /** UC-071: đánh giá bị kiểm duyệt (ẩn/gỡ). */
    public void reviewModerated(Review r) {
        dispatch("REVIEW_MODERATED_CUSTOMER", r.getCustomer(), NotificationCategory.REVIEW,
                "Đánh giá của bạn được kiểm duyệt",
                "Đánh giá của bạn đã chuyển trạng thái " + r.getStatus() + ".",
                "/profile/reviews",
                Map.of("status", s(r.getStatus())));
    }

    // ==================================================================
    // Mô hình vé
    //
    // Gym KHÔNG còn nhận thông báo "có booking chờ duyệt" — gym không duyệt
    // lịch nữa (quyết định #7). Thứ gym cần biết chỉ là "có người đặt ngày nào".
    // ==================================================================

    private User gymUser(Ticket t) {
        GymProfile g = t.getGymProfile();
        return g != null ? g.getUser() : null;
    }

    /** Thanh toán vé thành công — khách yên tâm, gym biết có doanh thu mới. */
    public void ticketPaid(Ticket t) {
        Map<String, String> vars = Map.of(
                "ticketId", s(t.getId()), "ticketName", s(t.getTicketType().getName()),
                "amount", money(t.getPayableAmount()));
        dispatch("TICKET_PAID_CUSTOMER", t.getCustomer(), NotificationCategory.PAYMENT,
                "Vé đã kích hoạt",
                "Vé \"" + t.getTicketType().getName() + "\" đã sẵn sàng. Chọn ngày tập để bắt đầu.",
                "/schedule?ticketId=" + t.getId() + "&mode=book", vars);
        // Gym chưa có trang danh sách vé đã bán; bảng điều khiển /gym là chỗ duy
        // nhất liệt kê vé mới (5 vé gần nhất). Link cũ /gym/tickets là 404.
        dispatch("TICKET_PAID_GYM", gymUser(t), NotificationCategory.PAYMENT,
                "Có vé mới được bán",
                "Khách vừa mua vé \"" + t.getTicketType().getName() + "\" tại "
                        + t.getGymBranch().getName() + ".",
                "/gym", vars);
    }

    /** Hết hạn cửa sổ thanh toán — vé bị huỷ, khách phải biết vì sao. */
    public void ticketPaymentExpired(Ticket t) {
        dispatch("TICKET_PAYMENT_EXPIRED", t.getCustomer(), NotificationCategory.PAYMENT,
                "Vé đã huỷ do quá hạn thanh toán",
                "Vé \"" + t.getTicketType().getName() + "\" bị huỷ vì chưa nhận được thanh toán. "
                        + "Điểm thưởng và lượt voucher (nếu có) đã được hoàn lại.",
                "/profile/tickets", Map.of("ticketId", s(t.getId())));
    }

    /** Chuyển khoản không khớp (thiếu tiền / vào sau khi hết hạn) — khách phải biết. */
    public void ticketPaymentFailed(Ticket t, String reason) {
        dispatch("TICKET_PAYMENT_FAILED", t.getCustomer(), NotificationCategory.PAYMENT,
                "Thanh toán vé chưa thành công",
                "Vé \"" + t.getTicketType().getName() + "\" chưa được kích hoạt: " + reason + ".",
                "/profile/tickets",
                Map.of("ticketId", s(t.getId()), "reason", s(reason)));
    }

    /** Khách đặt ngày tập — gym cần biết ai đến ngày nào; PT chỉ nhận khi được chọn. */
    public void sessionBooked(TrainingSession session) {
        Ticket t = session.getTicket();
        Map<String, String> vars = Map.of(
                "sessionId", s(session.getId()), "date", date(session.getSessionDate()),
                "customerName", s(t.getCustomer().getFullName()));
        dispatch("SESSION_BOOKED_GYM", gymUser(t), NotificationCategory.BOOKING,
                "Có lịch tập mới",
                t.getCustomer().getFullName() + " sẽ tập ngày " + date(session.getSessionDate())
                        + " tại " + t.getGymBranch().getName() + ".",
                "/gym/calendar", vars);
        if (session.getPtProfile() != null) {
            dispatch("SESSION_BOOKED_PT", session.getPtProfile().getUser(), NotificationCategory.BOOKING,
                    "Bạn có buổi dạy mới",
                    "Buổi " + date(session.getSessionDate()) + " lúc " + time(session.getPtSlotStart())
                            + " với " + t.getCustomer().getFullName() + ".",
                    "/trainer/sessions", vars);
        }
    }

    /** Dời ngày (vé DAY) — gym và PT đang giữ chỗ ngày cũ phải được báo. */
    public void sessionRescheduled(TrainingSession session, java.time.LocalDate oldDate) {
        Ticket t = session.getTicket();
        String body = t.getCustomer().getFullName() + " dời buổi tập từ " + oldDate
                + " sang " + date(session.getSessionDate()) + ".";
        Map<String, String> vars = Map.of(
                "sessionId", s(session.getId()), "oldDate", date(oldDate),
                "newDate", date(session.getSessionDate()));
        dispatch("SESSION_RESCHEDULED_GYM", gymUser(t), NotificationCategory.BOOKING,
                "Lịch tập được dời", body, "/gym/calendar", vars);
        if (session.getPtProfile() != null) {
            dispatch("SESSION_RESCHEDULED_PT", session.getPtProfile().getUser(),
                    NotificationCategory.BOOKING, "Buổi dạy được dời", body, "/trainer/sessions", vars);
        }
    }

    /** Câu 34: bổ sung/đổi PT cho một ngày — PT mới cần biết mình vừa có lịch. */
    public void sessionPtAssigned(TrainingSession session) {
        if (session.getPtProfile() == null) return;
        Ticket t = session.getTicket();
        dispatch("SESSION_PT_ASSIGNED", session.getPtProfile().getUser(), NotificationCategory.BOOKING,
                "Bạn được chọn cho một buổi tập",
                "Buổi " + date(session.getSessionDate()) + " lúc " + time(session.getPtSlotStart())
                        + " với " + t.getCustomer().getFullName() + ".",
                "/trainer/sessions",
                Map.of("sessionId", s(session.getId()), "date", date(session.getSessionDate())));
    }

    public void sessionPtReleased(Long sessionId, User formerTrainer, java.time.LocalDate oldDate,
                                  java.time.LocalTime oldStart) {
        dispatch("SESSION_PT_RELEASED", formerTrainer, NotificationCategory.BOOKING,
                "Buổi tập đã chuyển sang PT khác",
                "Bạn không còn phụ trách buổi tập ngày " + date(oldDate) + " lúc " + time(oldStart) + ".",
                "/trainer/sessions",
                Map.of("sessionId", s(sessionId), "date", date(oldDate), "time", time(oldStart)));
    }

    /**
     * Câu 31/33: gym xác nhận PT có đến kèm ảnh — khách thấy bằng chứng.
     *
     * <p>Mọi thông báo cấp BUỔI TẬP đều về {@code /schedule}: không có route
     * {@code /sessions/{id}}, và lịch đặt là nơi duy nhất khách xem chi tiết
     * buổi, chọn HLV thay thế hay dời ngày. {@code /profile/sessions} cũng chỉ
     * redirect về đây.
     */
    public void ptSessionConfirmed(TrainingSession session) {
        dispatch("SESSION_PT_CONFIRMED", session.getTicket().getCustomer(),
                NotificationCategory.BOOKING,
                "Phòng gym đã xác nhận buổi tập có PT",
                "Buổi " + date(session.getSessionDate()) + " đã được phòng gym xác nhận kèm ảnh.",
                "/schedule",
                Map.of("sessionId", s(session.getId()), "date", date(session.getSessionDate())));
    }

    public void sessionAttendanceRecorded(TrainingSession session, boolean forTrainer) {
        var status = forTrainer ? session.getPtAttendanceStatus() : session.getAttendanceStatus();
        String participant = forTrainer ? "Huấn luyện viên" : "Học viên";
        String result = status == com.fitmatch.common.enums.AttendanceStatus.PRESENT ? "Có mặt" : "Vắng mặt";
        String body = participant + ": " + result + " trong buổi tập ngày " + date(session.getSessionDate()) + ".";
        Map<String, String> vars = Map.of("sessionId", s(session.getId()), "date", date(session.getSessionDate()),
                "participant", participant, "status", result);
        dispatch("SESSION_ATTENDANCE_RECORDED", session.getTicket().getCustomer(), NotificationCategory.BOOKING,
                "Kết quả điểm danh buổi tập", body, customerSessionLink(session), vars);
        if (session.getPtProfile() != null) {
            dispatch("SESSION_ATTENDANCE_RECORDED", session.getPtProfile().getUser(), NotificationCategory.BOOKING,
                    "Kết quả điểm danh buổi tập", body, "/trainer/sessions", vars);
        }
    }

    public void sessionCancelledByGym(TrainingSession session) {
        dispatch("SESSION_CANCELLED_BY_GYM", session.getTicket().getCustomer(), NotificationCategory.BOOKING,
                "Phòng gym đã hủy lịch tập",
                "Buổi ngày " + date(session.getSessionDate()) + " đã được hủy. Bạn có thể mở buổi tập để đặt bù.",
                customerSessionLink(session), Map.of("reason", session.getStatusReason()));
    }

    public void groupClassCancelled(TrainingSession session, String reason) {
        String className = session.getGroupClass().getClassName();
        dispatch("GROUP_CLASS_CANCELLED", session.getTicket().getCustomer(), NotificationCategory.BOOKING,
                "Lớp nhóm đã hủy",
                "Lớp “" + className + "” ngày " + date(session.getSessionDate()) + " sẽ không mở. "
                        + reason + ". Khoản đã thanh toán cho suất này được hoàn vào ví FitMatch.",
                customerSessionLink(session),
                Map.of("className", className, "date", date(session.getSessionDate()), "reason", reason));
    }

    private static String customerSessionLink(TrainingSession session) {
        return "/schedule?date=" + session.getSessionDate() + "&sessionId=" + session.getId();
    }

    /**
     * Câu 36: buổi tập xong là mốc mở đánh giá HLV — mời ngay lúc người tập còn
     * nhớ rõ, đừng để họ tự phát hiện ra là mình được đánh giá.
     *
     * <p>Chỉ gửi khi buổi CÓ HLV: buổi tự tập không có ai để chấm. Khác với đánh
     * giá phòng gym (mở khi dùng hết vé, một lần cho cả vé), cái này mở theo TỪNG
     * buổi nên một vé gói 10 ngày có PT sẽ mời 10 lần — mỗi buổi một HLV khác nhau
     * là chuyện bình thường.
     *
     * <p>Ngoại lệ của quy ước "thông báo cấp buổi tập về {@code /schedule}" ở
     * {@link #ptSessionConfirmed}: thông báo này MỜI LÀM một việc, nên phải đưa
     * tới đúng chỗ làm được việc đó. Thả khách xuống lịch tháng là bắt họ tự nhớ
     * ra buổi nào rồi đi tìm ô ngày đúng; {@code /profile/reviews} có sẵn danh
     * sách buổi đang chờ chấm. Cùng đích với {@link #ticketUsedUp}.
     */
    public void sessionDoneReviewPt(TrainingSession session) {
        if (session.getPtProfile() == null) return;
        String ptName = session.getPtProfile().getDisplayName();
        dispatch("SESSION_DONE_REVIEW_PT", session.getTicket().getCustomer(),
                NotificationCategory.REVIEW,
                "Đánh giá HLV buổi vừa tập?",
                "Buổi ngày " + date(session.getSessionDate()) + " với HLV " + ptName
                        + " đã hoàn thành. Chấm điểm buổi tập này để HLV và người tập sau đều "
                        + "biết mình đang chọn ai.",
                customerSessionLink(session),
                Map.of("ptName", s(ptName), "date", date(session.getSessionDate())));
    }

    /** Tiền vé đã về ví khả dụng của gym (số ròng sau hoa hồng). */
    public void ticketSettlementReleased(Ticket t, java.math.BigDecimal netAmount) {
        dispatch("TICKET_SETTLEMENT_RELEASED", gymUser(t), NotificationCategory.PAYMENT,
                "Tiền đã về ví",
                "Vé #" + t.getId() + " đã giải ngân " + netAmount + " đ vào số dư khả dụng.",
                "/gym/wallet",
                Map.of("ticketId", s(t.getId()), "amount", money(netAmount)));
    }

    /** Vé sắp hết hạn mà khách chưa dùng hết — nhắc trước khi mất tiền (câu 32). */
    public void ticketExpiringSoon(Ticket t, long daysLeft) {
        dispatch("TICKET_EXPIRING_SOON", t.getCustomer(), NotificationCategory.BOOKING,
                "Vé sắp hết hạn",
                "Vé \"" + t.getTicketType().getName() + "\" còn " + daysLeft
                        + " ngày là hết hạn. Đặt lịch ngay để không mất quyền dùng.",
                "/schedule?ticketId=" + t.getId() + "&mode=book",
                Map.of("ticketId", s(t.getId()), "daysLeft", s(daysLeft)));
    }

    /** Vé đã hết hạn — tiền về gym, khách không hoàn được nữa (câu 32). */
    public void ticketExpired(Ticket t) {
        dispatch("TICKET_EXPIRED", t.getCustomer(), NotificationCategory.BOOKING,
                "Vé đã hết hạn",
                "Vé \"" + t.getTicketType().getName() + "\" đã quá hạn sử dụng ngày "
                        + dateOf(t.getExpiresAt()) + " và không còn hoàn tiền được.",
                "/profile/tickets", Map.of("ticketId", s(t.getId())));
    }

    /** Vé đã dùng hết — mở đánh giá phòng gym (câu 17). */
    public void ticketUsedUp(Ticket t) {
        // Đưa thẳng tới chỗ viết đánh giá, đúng việc thông báo đang mời làm —
        // cùng đích với nút "Đánh giá" ở màn Vé của tôi.
        dispatch("TICKET_USED_UP", t.getCustomer(), NotificationCategory.BOOKING,
                "Bạn đã dùng hết vé",
                "Vé \"" + t.getTicketType().getName() + "\" đã hoàn tất. "
                        + "Bạn có thể đánh giá phòng gym ngay bây giờ.",
                "/profile/reviews", Map.of("ticketId", s(t.getId())));
    }

    /** Hoàn tiền đã thực thi — nói rõ luôn số buổi bị huỷ kèm (câu 12). */
    public void ticketRefundExecuted(Ticket t, java.math.BigDecimal amount, int cancelledSessions) {
        String body = "Đã hoàn " + amount + " đ vào ví của bạn cho vé \""
                + t.getTicketType().getName() + "\"."
                + (cancelledSessions > 0
                        ? " " + cancelledSessions + " buổi tập đã đặt bị huỷ theo." : "");
        dispatch("TICKET_REFUND_EXECUTED", t.getCustomer(), NotificationCategory.PAYMENT,
                "Yêu cầu hoàn tiền đã được duyệt", body, "/profile/tickets",
                Map.of("ticketId", s(t.getId()), "amount", money(amount),
                        "cancelledSessions", s(cancelledSessions)));
    }

    /** Từ chối hoàn — khách phải biết và biết luôn đường đi tiếp. */
    public void ticketRefundRejected(Ticket t, java.math.BigDecimal amount, String note) {
        dispatch("TICKET_REFUND_REJECTED", t.getCustomer(), NotificationCategory.PAYMENT,
                "Yêu cầu hoàn tiền bị từ chối",
                "Yêu cầu hoàn " + amount + " đ cho vé \"" + t.getTicketType().getName()
                        + "\" đã bị từ chối: " + note
                        + ". Nếu chưa đồng ý, bạn có thể mở tranh chấp cho vé này.",
                "/profile/tickets",
                Map.of("ticketId", s(t.getId()), "amount", money(amount), "note", s(note)));
    }

    /** Bên liên quan của một tranh chấp vé: khách, gym, và PT của buổi (nếu có). */
    private User[] ticketDisputeParties(Dispute d) {
        Ticket t = d.getTicket();
        User pt = d.getSession() != null && d.getSession().getPtProfile() != null
                ? d.getSession().getPtProfile().getUser() : null;
        return new User[]{t.getCustomer(), gymUser(t), pt};
    }

    private String ticketDisputeLinkFor(Dispute d, User recipient) {
        if (recipient == null) return "/notifications";
        User gym = gymUser(d.getTicket());
        if (gym != null && recipient.getUsername().equals(gym.getUsername())) return "/gym/disputes";
        User pt = d.getSession() != null && d.getSession().getPtProfile() != null
                ? d.getSession().getPtProfile().getUser() : null;
        if (pt != null && recipient.getUsername().equals(pt.getUsername())) return "/trainer/disputes";
        return "/profile/disputes";
    }

    public void disputeOpened(Dispute d, String openerUsername) {
        // Câu 34: nói rõ tranh chấp thuộc cấp vé hay cấp buổi — hai thứ này khác
        // nhau cả về số tiền lẫn về việc ai cần trả lời.
        String scope = d.getSession() != null
                ? "buổi tập ngày " + date(d.getSession().getSessionDate())
                : "vé #" + d.getTicket().getId();
        Map<String, String> vars = Map.of("disputeId", s(d.getId()),
                "ticketId", s(d.getTicket().getId()), "scope", scope);
        for (User u : ticketDisputeParties(d)) {
            if (u != null && !u.getUsername().equals(openerUsername)) {
                dispatch("DISPUTE_OPENED_PARTY", u, NotificationCategory.DISPUTE,
                        "Tranh chấp mới",
                        "Tranh chấp #" + d.getId() + " liên quan " + scope + " vừa được mở.",
                        ticketDisputeLinkFor(d, u), vars);
            }
        }
    }

    public void disputeGymEvidenceRequested(Dispute d) {
        dispatch("DISPUTE_GYM_EVIDENCE_REQUESTED", gymUser(d.getTicket()), NotificationCategory.DISPUTE,
                "Yêu cầu gửi bằng chứng", "Quản trị viên yêu cầu Gym phản hồi tranh chấp #" + d.getId() + ".",
                "/gym/disputes", Map.of("disputeId", s(d.getId())));
    }

    public void disputeResolved(Dispute d) {
        Map<String, String> vars = Map.of(
                "disputeId", s(d.getId()), "resolution", s(d.getResolution()));
        for (User u : ticketDisputeParties(d)) {
            dispatch("DISPUTE_RESOLVED_PARTY", u, NotificationCategory.DISPUTE,
                    "Tranh chấp đã được giải quyết",
                    "Tranh chấp #" + d.getId() + " kết luận: " + d.getResolution() + ".",
                    ticketDisputeLinkFor(d, u), vars);
        }
    }

    /**
     * PT bị Admin đình chỉ nhưng đã có khách chọn cho ngày cụ thể. Đình chỉ KHÔNG
     * bị chặn (đó là hành động an toàn), nên khách phải được báo để tự đổi PT —
     * nếu không thì một PT đang bị đình chỉ vẫn xuất hiện trong lịch của họ.
     */
    public void ptSuspendedAffectsSession(TrainingSession session, String reason) {
        Ticket t = session.getTicket();
        dispatch("PT_SUSPENDED_AFFECTS_SESSION", t.getCustomer(), NotificationCategory.BOOKING,
                "Buổi tập cần chọn lại PT",
                "PT của buổi ngày " + date(session.getSessionDate()) + " tạm thời không thể phục vụ"
                        + (reason != null && !reason.isBlank() ? " (" + reason + ")" : "")
                        + ". Vui lòng chọn PT khác cho buổi này.",
                "/schedule",
                Map.of("sessionId", s(session.getId()), "date", date(session.getSessionDate()),
                        "reason", s(reason)));
    }

    // ----- Vận hành nhân sự: ca làm việc & đơn nghỉ của PT (V85-V89) -----

    /**
     * V85: cảnh báo GYM khi một PT đang ACTIVE nhưng chưa được xếp ca nào.
     * Thay {@code ptAvailabilityBelowThreshold} cũ — ở mô hình mới PT không tự
     * khai lịch nữa, nên "khai dưới 20 ngày" không còn là lỗi của PT mà là việc
     * Gym chưa làm. Chỉ gửi cho Gym: PT không có quyền tự sửa.
     */
    public void ptNotRostered(User gymOwner, String ptName, int days) {
        dispatch("PT_SHIFT_NOT_ROSTERED", gymOwner, NotificationCategory.WORKFORCE,
                "PT chưa được xếp ca",
                "PT " + ptName + " đang hoạt động nhưng chưa có ca nào trong " + days
                        + " ngày tới — khách không đặt được HLV này.",
                "/gym/pts",
                Map.of("ptName", s(ptName), "days", s(days)));
    }

    /** PT gửi đơn nghỉ — Gym Operator phải biết ngay vì slot chỉ khoá sau khi duyệt. */
    public void ptLeaveSubmitted(User gymOwner, String ptName, PtLeaveRequest request) {
        dispatch("PT_LEAVE_SUBMITTED", gymOwner, NotificationCategory.WORKFORCE,
                "PT gửi đơn xin nghỉ",
                ptName + " xin nghỉ từ " + date(request.getFromDate()) + " đến " + date(request.getToDate())
                        + " (" + request.getType() + "): " + request.getReason()
                        + ". Vào duyệt đơn để chốt lịch.",
                "/gym/schedule",
                Map.of("ptName", s(ptName), "fromDate", date(request.getFromDate()),
                        "toDate", date(request.getToDate()), "type", s(request.getType()),
                        "reason", s(request.getReason())));
    }

    /** Gym duyệt đơn — kèm số buổi của khách bị ảnh hưởng để PT biết hệ quả. */
    public void ptLeaveApproved(User ptUser, PtLeaveRequest request, int affectedSessions) {
        dispatch("PT_LEAVE_APPROVED", ptUser, NotificationCategory.WORKFORCE,
                "Đơn nghỉ đã được duyệt",
                "Đơn nghỉ " + date(request.getFromDate()) + " - " + date(request.getToDate())
                        + " đã được duyệt. Số buổi tập bị ảnh hưởng: " + affectedSessions + ".",
                "/trainer/availability",
                Map.of("fromDate", date(request.getFromDate()), "toDate", date(request.getToDate()),
                        "affected", s(affectedSessions)));
    }

    /** Gym từ chối — lý do bắt buộc, PT cần biết để sắp xếp lại. */
    public void ptLeaveRejected(User ptUser, PtLeaveRequest request, String reason) {
        dispatch("PT_LEAVE_REJECTED", ptUser, NotificationCategory.WORKFORCE,
                "Đơn nghỉ bị từ chối",
                "Đơn nghỉ " + date(request.getFromDate()) + " - " + date(request.getToDate())
                        + " bị từ chối: " + reason + ". Lịch ca của bạn giữ nguyên.",
                "/trainer/availability",
                Map.of("fromDate", date(request.getFromDate()), "toDate", date(request.getToDate()),
                        "reason", s(reason)));
    }

    /**
     * Quyết định §4.1: buổi tập mất PT — KHÁCH là người quyết. Thông báo phải
     * nêu đủ hai lựa chọn và số tiền, nếu không khách sẽ không hiểu vì sao buổi
     * vẫn còn trên lịch mà không có tên huấn luyện viên.
     */
    public void sessionPtCreditRestored(com.fitmatch.entity.SessionPtCancellation cancellation) {
        TrainingSession session = cancellation.getTrainingSession();
        Ticket ticket = session.getTicket();
        String oldDate = date(cancellation.getFormerSessionDate());
        String oldTime = time(cancellation.getFormerSlotStart());
        String ptName = cancellation.getFormerPtProfile().getDisplayName();
        String body = "HLV " + ptName + " đã hủy ca " + oldTime + " ngày " + oldDate + ". ";
        dispatch("SESSION_PT_CREDIT_RESTORED", ticket.getCustomer(), NotificationCategory.BOOKING,
                "Đã trả lại lượt PT",
                body + "Lượt PT đã được trả vào vé. Mở lịch để xem và chọn ca tập thay thế.",
                "/schedule", Map.of("ptName", s(ptName), "date", oldDate, "slotStart", oldTime));
        dispatch("SESSION_PT_CANCELLED_GYM", gymUser(ticket), NotificationCategory.BOOKING,
                "HLV đã hủy lịch", body + "Lượt PT đã được trả lại cho khách.",
                "/gym/calendar", Map.of("ptName", s(ptName), "date", oldDate, "slotStart", oldTime));
    }

    public void ptExtensionDecided(com.fitmatch.entity.SessionPtCancellation cancellation) {
        Ticket ticket = cancellation.getTrainingSession().getTicket();
        String body = "APPROVED".equals(cancellation.getExtensionStatus())
                ? "Vé đã được gia hạn " + cancellation.getExtensionDays() + " ngày để đặt bù lượt PT."
                : "Yêu cầu gia hạn vé đã được xem xét.";
        dispatch("PT_EXTENSION_DECIDED", ticket.getCustomer(), NotificationCategory.BOOKING,
                "Kết quả yêu cầu gia hạn", body + " " + cancellation.getExtensionDecision(),
                "/schedule", Map.of());
    }

    public void sessionPtCancelled(TrainingSession session, String ptName,
                                   java.time.LocalTime slotStart, BigDecimal refundAmount) {
        Ticket ticket = session.getTicket();
        dispatch("SESSION_PT_CANCELLED", ticket.getCustomer(), NotificationCategory.BOOKING,
                "HLV của buổi tập xin nghỉ",
                "HLV " + ptName + " không thể phụ trách buổi ngày " + date(session.getSessionDate())
                        + " lúc " + slotStart + ". Bạn có thể chọn HLV khác hoặc nhận hoàn "
                        + money(refundAmount) + " phụ phí HLV của ngày này.",
                "/schedule",
                Map.of("ptName", s(ptName), "date", date(session.getSessionDate()),
                        "slotStart", time(slotStart), "refundAmount", money(refundAmount)));
    }

    /** Khách không quyết tới ngày tập — hệ thống tự hoàn để khách không thiệt. */
    /**
     * V94: khách huỷ một ngày tập. Báo cả ba phía vì cả ba đều phải làm gì đó —
     * khách xác nhận số tiền đã về ví, gym thấy một ô lịch vừa trống ra, và HLV
     * biết khung giờ của mình đã được trả lại (buổi biến mất khỏi lịch dạy mà
     * không một dòng thông báo nào là cách nhanh nhất để HLV tưởng hệ thống lỗi).
     */
    public void sessionCancelledByCustomer(TrainingSession session, BigDecimal refundAmount,
                                           BigDecimal refundPercent, long hoursAhead) {
        Ticket t = session.getTicket();
        Map<String, String> customerVars = Map.of(
                "date", date(session.getSessionDate()),
                "refundAmount", money(refundAmount),
                "percent", percent(refundPercent));
        dispatch("SESSION_CANCELLED_CUSTOMER", t.getCustomer(), NotificationCategory.BOOKING,
                "Đã huỷ buổi tập ngày " + date(session.getSessionDate()),
                "Buổi tập ngày " + date(session.getSessionDate()) + " đã được huỷ. Số tiền hoàn lại: "
                        + money(refundAmount) + " (tương đương " + percent(refundPercent)
                        + "% giá trị một ngày tập) và đã vào ví của bạn.",
                "/profile/wallet", customerVars);

        dispatch("SESSION_CANCELLED_GYM", gymUser(t), NotificationCategory.BOOKING,
                "Khách huỷ buổi tập ngày " + date(session.getSessionDate()),
                t.getCustomer().getFullName() + " đã huỷ buổi tập ngày "
                        + date(session.getSessionDate()) + ". Báo trước " + hoursAhead
                        + " giờ nên hoàn " + percent(refundPercent) + "% giá trị ngày tập.",
                "/gym/calendar",
                Map.of("customerName", s(t.getCustomer().getFullName()),
                        "date", date(session.getSessionDate()),
                        "hours", s(hoursAhead), "percent", percent(refundPercent)));

        if (session.getPtProfile() != null) {
            dispatch("SESSION_CANCELLED_PT", session.getPtProfile().getUser(),
                    NotificationCategory.BOOKING,
                    "Buổi dạy ngày " + date(session.getSessionDate()) + " đã bị huỷ",
                    "Khách đã huỷ buổi tập ngày " + date(session.getSessionDate()) + " lúc "
                            + time(session.getPtSlotStart()) + ". Khung giờ này của bạn đã được trả lại.",
                    "/trainer/sessions",
                    Map.of("date", date(session.getSessionDate()),
                            "slot", time(session.getPtSlotStart())));
        }
    }

    public void sessionPtAutoRefunded(TrainingSession session, BigDecimal refundAmount) {
        Ticket ticket = session.getTicket();
        dispatch("SESSION_PT_AUTO_REFUNDED", ticket.getCustomer(), NotificationCategory.BOOKING,
                "Đã hoàn phụ phí HLV của buổi tập",
                "Buổi ngày " + date(session.getSessionDate()) + " không được chọn HLV thay thế nên "
                        + money(refundAmount) + " phụ phí HLV đã được hoàn vào ví của bạn.",
                "/profile/wallet",
                Map.of("date", date(session.getSessionDate()), "refundAmount", money(refundAmount)));
    }
}
