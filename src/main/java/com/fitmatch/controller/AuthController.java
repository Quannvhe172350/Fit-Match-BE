package com.fitmatch.controller;

import com.fitmatch.common.response.ApiResponse;
import com.fitmatch.dto.auth.AuthResponse;
import com.fitmatch.dto.auth.ChangePasswordRequest;
import com.fitmatch.dto.auth.LoginRequest;
import com.fitmatch.dto.auth.ForgotPasswordRequest;
import com.fitmatch.dto.auth.GoogleLoginRequest;
import com.fitmatch.dto.auth.RefreshTokenRequest;
import com.fitmatch.dto.auth.RegisterRequest;
import com.fitmatch.dto.auth.ResendVerificationRequest;
import com.fitmatch.dto.auth.ResetPasswordRequest;
import com.fitmatch.dto.auth.VerifyEmailRequest;
import com.fitmatch.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@Tag(name = "A. Authentication", description = "Đăng ký, đăng nhập, xác minh email, đổi/đặt lại mật khẩu (UC-01 → UC-06)")
public class AuthController {

    private final AuthService authService;
    private final com.fitmatch.security.SessionCookies sessionCookies;

    @Operation(
            summary = "UC-001 — Đăng ký tài khoản (Customer / Gym Operator)",
            description = """
                    Actor: **Guest**. Tạo tài khoản theo accountType: CUSTOMER (mặc định) hoặc GYM_OPERATOR.
                    Không nhận Role trực tiếp từ client (chống leo thang đặc quyền); PT do Gym tạo (UC-019).
                    Gửi email xác minh; chưa cấp phiên trước khi xác minh.
                    Lỗi: 409 nếu username/email đã tồn tại; 400 nếu validation thất bại.
                    """)
    @SecurityRequirements // public
    @PostMapping("/register")
    public ResponseEntity<ApiResponse<Void>> register(@Valid @RequestBody RegisterRequest request) {
        authService.register(request);
        // BE-2: không trả token — user phải verify email rồi login.
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Registration successful. Please verify your email.", null));
    }

    @Operation(
            summary = "UC-002 — Xác minh email",
            description = "Actor: **Guest**. Xác minh email bằng token một lần (TTL 24h). Lỗi: 400 token không hợp lệ/hết hạn; 409 email đã xác minh.")
    @SecurityRequirements // public
    @PostMapping("/verify-email")
    public ResponseEntity<ApiResponse<Void>> verifyEmail(@Valid @RequestBody VerifyEmailRequest request) {
        authService.verifyEmail(request);
        return ResponseEntity.ok(ApiResponse.success("Email verified successfully", null));
    }

    @Operation(
            summary = "UC-002 — Gửi lại email xác minh",
            description = "Actor: **Guest**. Phát hành lại token xác minh cho email chưa verify. Lỗi: 404 không tìm thấy email; 409 đã xác minh.")
    @SecurityRequirements // public
    @PostMapping("/resend-verification")
    public ResponseEntity<ApiResponse<Void>> resendVerification(@Valid @RequestBody ResendVerificationRequest request) {
        authService.resendVerification(request);
        return ResponseEntity.ok(ApiResponse.success("Verification email sent", null));
    }

    @Operation(
            summary = "UC-004 — Quên mật khẩu",
            description = "Actor: **All**. Gửi token đặt lại mật khẩu qua email (TTL 30 phút). Luôn trả 200 dù email không tồn tại (chống account enumeration).")
    @SecurityRequirements // public
    @PostMapping("/forgot-password")
    public ResponseEntity<ApiResponse<Void>> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
        authService.forgotPassword(request);
        return ResponseEntity.ok(ApiResponse.success("If the email exists, a reset link has been sent", null));
    }

    @Operation(
            summary = "UC-004 — Đặt lại mật khẩu",
            description = "Actor: **All**. Đặt lại mật khẩu bằng token reset. Lỗi: 400 token không hợp lệ/hết hạn.")
    @SecurityRequirements // public
    @PostMapping("/reset-password")
    public ResponseEntity<ApiResponse<Void>> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        authService.resetPassword(request);
        return ResponseEntity.ok(ApiResponse.success("Password has been reset successfully", null));
    }

    @Operation(
            summary = "UC-003 — Đăng nhập",
            description = "Actor: **All**. Trả về access token + refresh token. Lỗi: 401 sai thông tin đăng nhập; 403 tài khoản bị khoá.")
    @SecurityRequirements // public
    @PostMapping("/login")
    public ResponseEntity<ApiResponse<AuthResponse>> login(@Valid @RequestBody LoginRequest request) {
        AuthResponse response = authService.login(request);
        return sessionResponse("Login successful", response);
    }

    @Operation(
            summary = "UC-003 — Đăng nhập bằng Google",
            description = """
                    Actor: **Guest**. Nhận ID token từ Google Identity Services phía FE, xác minh chữ ký +
                    audience rồi trả access/refresh token như đăng nhập thường.
                    Chưa có tài khoản -> tạo mới role CUSTOMER, email coi như đã xác minh.
                    Email trùng tài khoản chưa liên kết -> yêu cầu dùng tài khoản mật khẩu hiện có.
                    Lỗi: 401 token không hợp lệ/hết hạn; 403 tài khoản bị khoá hoặc email Google chưa xác minh;
                    503 server chưa cấu hình GOOGLE_OAUTH_CLIENT_IDS.
                    """)
    @SecurityRequirements // public
    @PostMapping("/google")
    public ResponseEntity<ApiResponse<AuthResponse>> googleLogin(@Valid @RequestBody GoogleLoginRequest request) {
        AuthResponse response = authService.googleLogin(request);
        return sessionResponse("Login successful", response);
    }

    @Operation(
            summary = "UC-003 — Làm mới token",
            description = "Actor: **All**. Đọc cookie refresh HttpOnly, yêu cầu X-FitMatch-Request: 1 và Origin hợp lệ. Refresh dùng một lần. Lỗi: 401 phiên không hợp lệ/hết hạn.")
    @SecurityRequirements // public
    @PostMapping("/refresh")
    public ResponseEntity<ApiResponse<AuthResponse>> refreshToken(jakarta.servlet.http.HttpServletRequest request,
            jakarta.servlet.http.HttpServletResponse servletResponse) {
        String token = sessionCookies.read(request);
        try {
            if (token == null) throw new com.fitmatch.exception.BusinessException(com.fitmatch.common.enums.ErrorCode.TOKEN_INVALID);
            return sessionResponse("Token refreshed", authService.refreshToken(new RefreshTokenRequest(token)));
        } catch (com.fitmatch.exception.BusinessException e) {
            servletResponse.addHeader("Set-Cookie", sessionCookies.clear());
            throw e;
        }
    }

    @Operation(
            summary = "UC-003 — Đăng xuất",
            description = "Actor: **Authenticated**. JWT stateless: client tự huỷ token. Yêu cầu Bearer token.",
            security = @SecurityRequirement(name = "bearerAuth"))
    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(@AuthenticationPrincipal UserDetails userDetails,
            jakarta.servlet.http.HttpServletRequest request) {
        if (userDetails != null) authService.logout(userDetails.getUsername());
        else {
            String token = sessionCookies.read(request);
            if (token != null) try { authService.logoutByRefreshToken(token); }
            catch (com.fitmatch.exception.BusinessException ignored) { /* Idempotent logout clears stale cookies too. */ }
        }
        return ResponseEntity.ok().header("Set-Cookie", sessionCookies.clear())
                .header("Cache-Control", "no-store").body(ApiResponse.success("Logged out", null));
    }

    private ResponseEntity<ApiResponse<AuthResponse>> sessionResponse(String message, AuthResponse response) {
        return ResponseEntity.ok().header("Set-Cookie", sessionCookies.issue(response.getRefreshToken()))
                .header("Cache-Control", "no-store").body(ApiResponse.success(message, response));
    }

    @Operation(
            summary = "UC-004 — Đổi mật khẩu",
            description = "Actor: **Authenticated**. Đổi mật khẩu khi biết mật khẩu cũ. Lỗi: 401 mật khẩu cũ sai.",
            security = @SecurityRequirement(name = "bearerAuth"))
    @PutMapping("/change-password")
    public ResponseEntity<ApiResponse<Void>> changePassword(@AuthenticationPrincipal UserDetails userDetails,
                                                            @Valid @RequestBody ChangePasswordRequest request) {
        authService.changePassword(userDetails.getUsername(), request);
        return ResponseEntity.ok(ApiResponse.success("Password changed successfully", null));
    }
}
