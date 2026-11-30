package com.fitmatch.exception;

import com.fitmatch.common.enums.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.core.MethodParameter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** P2: các handler mới trả mã đúng và KHÔNG lộ chi tiết nội bộ ra client. */
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    private HttpServletRequest req() {
        HttpServletRequest r = mock(HttpServletRequest.class);
        when(r.getRequestURI()).thenReturn("/api/x");
        when(r.getMethod()).thenReturn("GET");
        return r;
    }

    @SuppressWarnings("unused")
    private void sampleHandler(String value) {
    }

    private MethodParameter sampleParam() throws NoSuchMethodException {
        return new MethodParameter(GlobalExceptionHandlerTest.class.getDeclaredMethod("sampleHandler", String.class), 0);
    }

    @Test
    void dataIntegrityViolation_returns409_withoutLeakingConstraint() {
        var ex = new DataIntegrityViolationException("Duplicate entry 'a@b.com' for key 'uk_users_email'");

        ResponseEntity<ErrorResponse> res = handler.handleDataIntegrity(ex, req());

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(res.getBody().getCode()).isEqualTo(ErrorCode.INVALID_STATE.name());
        // Không lộ tên constraint/SQL.
        assertThat(res.getBody().getMessage()).doesNotContain("uk_users_email");
    }

    @Test
    void typeMismatch_returns400() {
        var ex = new MethodArgumentTypeMismatchException("abc", Long.class, "id", null, null);

        ResponseEntity<ErrorResponse> res = handler.handleTypeMismatch(ex, req());

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(res.getBody().getCode()).isEqualTo(ErrorCode.VALIDATION_ERROR.name());
    }

    @Test
    void methodValidation_parameterError_returns400() throws NoSuchMethodException {
        HandlerMethodValidationException ex = mock(HandlerMethodValidationException.class);
        when(ex.isForReturnValue()).thenReturn(false);
        when(ex.getParameterValidationResults()).thenReturn(List.of(
                new ParameterValidationResult(sampleParam(), "bad",
                        List.of(new DefaultMessageSourceResolvable(
                                new String[]{"Positive"}, null, "must be positive")))));

        ResponseEntity<ErrorResponse> res = handler.handleMethodValidation(ex, req());

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(res.getBody().getCode()).isEqualTo(ErrorCode.VALIDATION_ERROR.name());
        assertThat(res.getBody().getMessage()).isEqualTo("must be positive");
    }

    @Test
    void methodValidation_returnValueError_returns500() {
        HandlerMethodValidationException ex = mock(HandlerMethodValidationException.class);
        when(ex.isForReturnValue()).thenReturn(true);

        ResponseEntity<ErrorResponse> res = handler.handleMethodValidation(ex, req());

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(res.getBody().getCode()).isEqualTo(ErrorCode.INTERNAL_ERROR.name());
        assertThat(res.getBody().getMessage()).isEqualTo(ErrorCode.INTERNAL_ERROR.getDefaultMessage());
    }

    @Test
    void missingHeader_returns400() throws NoSuchMethodException {
        var ex = new MissingRequestHeaderException("X-Idempotency-Key", sampleParam());

        ResponseEntity<ErrorResponse> res = handler.handleMissingHeader(ex, req());

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(res.getBody().getCode()).isEqualTo(ErrorCode.VALIDATION_ERROR.name());
        assertThat(res.getBody().getMessage()).isEqualTo("Required header: X-Idempotency-Key");
    }

    @Test
    void missingPart_returns400() {
        var ex = new MissingServletRequestPartException("file");

        ResponseEntity<ErrorResponse> res = handler.handleMissingPart(ex, req());

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(res.getBody().getCode()).isEqualTo(ErrorCode.VALIDATION_ERROR.name());
        assertThat(res.getBody().getMessage()).isEqualTo("Required upload part: file");
    }

    @Test
    void methodNotSupported_returns405WithAllowHeader() {
        var ex = new HttpRequestMethodNotSupportedException("DELETE", List.of("GET", "POST"));

        ResponseEntity<ErrorResponse> res = handler.handleMethodNotSupported(ex, req());

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(res.getBody().getCode()).isEqualTo(ErrorCode.METHOD_NOT_ALLOWED.name());
        assertThat(res.getHeaders().getAllow()).containsExactlyInAnyOrder(HttpMethod.GET, HttpMethod.POST);
    }

    @Test
    void mediaTypeNotSupported_returns415WithAcceptHeader() {
        var ex = new HttpMediaTypeNotSupportedException(
                MediaType.TEXT_PLAIN, List.of(MediaType.APPLICATION_JSON));

        ResponseEntity<ErrorResponse> res = handler.handleMediaTypeNotSupported(ex, req());

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(res.getBody().getCode()).isEqualTo(ErrorCode.UNSUPPORTED_MEDIA_TYPE.name());
        assertThat(res.getHeaders().getAccept()).contains(MediaType.APPLICATION_JSON);
    }

    @Test
    void missingRequestParameter_returns400() {
        var ex = new MissingServletRequestParameterException("branchId", "Long");

        ResponseEntity<ErrorResponse> res = handler.handleMissingRequestParameter(ex, req());

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(res.getBody().getCode()).isEqualTo(ErrorCode.VALIDATION_ERROR.name());
        assertThat(res.getBody().getMessage()).isEqualTo("Required parameter: branchId");
    }

    @Test
    void unreadableBody_returns400() {
        var ex = new HttpMessageNotReadableException("Unexpected token", (Throwable) null, null);

        ResponseEntity<ErrorResponse> res = handler.handleUnreadableBody(ex, req());

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(res.getBody().getCode()).isEqualTo(ErrorCode.VALIDATION_ERROR.name());
        assertThat(res.getBody().getMessage()).isEqualTo("Malformed request body or invalid field value");
    }

    @Test
    void optimisticLocking_returns409() {
        var ex = new OptimisticLockingFailureException("Row version mismatch");

        ResponseEntity<ErrorResponse> res = handler.handleOptimisticLock(ex, req());

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(res.getBody().getCode()).isEqualTo(ErrorCode.CONCURRENT_UPDATE.name());
        assertThat(res.getBody().getMessage()).isEqualTo(ErrorCode.CONCURRENT_UPDATE.getDefaultMessage());
    }

    @Test
    void noResourceFound_returns404() {
        var ex = new NoResourceFoundException(HttpMethod.GET, "api/x");

        ResponseEntity<ErrorResponse> res = handler.handleNoHandler(ex, req());

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(res.getBody().getCode()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND.name());
        assertThat(res.getBody().getMessage()).isEqualTo("No endpoint GET /api/x");
    }

    @Test
    void fallback_returnsGenericMessage_notLeakingException() {
        var ex = new RuntimeException("NullPointer at SecretService line 42");

        ResponseEntity<ErrorResponse> res = handler.handleException(ex, req());

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(res.getBody().getMessage()).isEqualTo(ErrorCode.INTERNAL_ERROR.getDefaultMessage());
        assertThat(res.getBody().getMessage()).doesNotContain("SecretService");
    }
}
