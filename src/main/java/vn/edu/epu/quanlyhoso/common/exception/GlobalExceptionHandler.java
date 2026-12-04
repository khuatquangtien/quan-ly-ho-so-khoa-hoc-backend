package vn.edu.epu.quanlyhoso.common.exception;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import jakarta.persistence.EntityNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import vn.edu.epu.quanlyhoso.common.dto.response.ApiMessageResponse;
import vn.edu.epu.quanlyhoso.common.dto.response.ErrorResponse;
import vn.edu.epu.quanlyhoso.project.exception.DuplicateSubmissionException;
import vn.edu.epu.quanlyhoso.project.exception.InvalidBudgetException;
import vn.edu.epu.quanlyhoso.project.exception.InvalidProjectStatusException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(ProfileIncompleteException.class)
    public ResponseEntity<ErrorResponse> handleProfileIncomplete(
            ProfileIncompleteException exception,
            HttpServletRequest request) {
        ResponseEntity<ErrorResponse> response = buildResponse(HttpStatus.FORBIDDEN,
                exception.getMessage(),
                request.getRequestURI(),
                null);
        response.getBody().setCode("PROFILE_INCOMPLETE");
        return response;
    }

    // --- CÁC EXCEPTION KHÔNG TÌM THẤY TÀI NGUYÊN (NOT FOUND) ---
    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleResourceNotFound(
            ResourceNotFoundException exception,
            HttpServletRequest request) {
        return buildResponse(HttpStatus.NOT_FOUND, exception.getMessage(), request.getRequestURI(), null);
    }

    @ExceptionHandler(EntityNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleEntityNotFound(
            EntityNotFoundException exception,
            HttpServletRequest request) {
        return buildResponse(HttpStatus.NOT_FOUND, exception.getMessage(), request.getRequestURI(), null);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleAccessDenied(
            AccessDeniedException exception,
            HttpServletRequest request) {
        return buildResponse(HttpStatus.FORBIDDEN, exception.getMessage(), request.getRequestURI(), null);
    }

    // --- CÁC EXCEPTION LOGIC NGHIỆP VỤ (BAD REQUEST) ---
    @ExceptionHandler({
            InvalidProjectStatusException.class,
            DuplicateSubmissionException.class,
            InvalidBudgetException.class,
            BusinessException.class
    })
    public ResponseEntity<ErrorResponse> handleBusinessException(
            BusinessException exception,
            HttpServletRequest request) {
        return buildResponse(HttpStatus.BAD_REQUEST, exception.getMessage(), request.getRequestURI(), null);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorResponse> handleIllegalArgument(
            IllegalArgumentException exception,
            HttpServletRequest request) {
        return buildResponse(HttpStatus.BAD_REQUEST, exception.getMessage(), request.getRequestURI(), null);
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ErrorResponse> handleIllegalState(
            IllegalStateException exception,
            HttpServletRequest request) {
        return buildResponse(HttpStatus.INTERNAL_SERVER_ERROR, exception.getMessage(), request.getRequestURI(), null);
    }

    // --- CÁC EXCEPTION ĐỒNG BỘ VALIDATION DỮ LIỆU ĐẦU VÀO ---
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleMethodArgumentNotValid(
            MethodArgumentNotValidException exception,
            HttpServletRequest request) {
        Map<String, String> validationErrors = new LinkedHashMap<>();
        for (FieldError fieldError : exception.getBindingResult().getFieldErrors()) {
            validationErrors.put(fieldError.getField(), fieldError.getDefaultMessage());
        }
        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "Validation failed",
                request.getRequestURI(),
                validationErrors);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorResponse> handleConstraintViolation(
            ConstraintViolationException exception,
            HttpServletRequest request) {
        Map<String, String> validationErrors = new LinkedHashMap<>();
        exception.getConstraintViolations().forEach(
                violation -> validationErrors.put(violation.getPropertyPath().toString(), violation.getMessage()));
        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "Validation failed",
                request.getRequestURI(),
                validationErrors);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleMethodArgumentTypeMismatch(
            MethodArgumentTypeMismatchException exception,
            HttpServletRequest request) {
        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "Invalid request parameter",
                request.getRequestURI(),
                null);
    }

    // --- LỖI PHÍA CLIENT DO SPRING MVC PHÁT HIỆN (thiếu tham số/tệp, sai phương thức, JSON hỏng, tệp quá lớn...) ---
    // Trước đây rơi vào handler Exception chung và trả 500, khiến lỗi của client bị ghi nhận như lỗi máy chủ.
    @ExceptionHandler({
            org.springframework.web.bind.ServletRequestBindingException.class,
            org.springframework.web.multipart.support.MissingServletRequestPartException.class,
            org.springframework.web.multipart.MultipartException.class,
            org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.HttpRequestMethodNotSupportedException.class,
            org.springframework.web.HttpMediaTypeException.class,
            org.springframework.web.servlet.resource.NoResourceFoundException.class
    })
    public ResponseEntity<ErrorResponse> handleClientRequestError(
            Exception exception,
            HttpServletRequest request) {
        HttpStatus status = HttpStatus.BAD_REQUEST;
        if (exception instanceof org.springframework.web.multipart.MaxUploadSizeExceededException) {
            status = HttpStatus.PAYLOAD_TOO_LARGE;
        } else if (exception instanceof org.springframework.web.ErrorResponse errorResponse) {
            HttpStatus resolved = HttpStatus.resolve(errorResponse.getStatusCode().value());
            status = resolved != null ? resolved : HttpStatus.BAD_REQUEST;
        }
        // Thông điệp chung theo mã lỗi: không trả nguyên văn thông điệp nội bộ của framework.
        return buildResponse(status, status.getReasonPhrase(), request.getRequestURI(), null);
    }

    // --- CSDL TẠM THỜI KHÔNG KHẢ DỤNG (mất kết nối MySQL, hết connection pool, timeout...) ---
    @ExceptionHandler({
            org.springframework.dao.DataAccessResourceFailureException.class,
            org.springframework.dao.QueryTimeoutException.class,
            org.springframework.transaction.CannotCreateTransactionException.class,
            org.springframework.dao.TransientDataAccessException.class
    })
    public ResponseEntity<ErrorResponse> handleDatabaseUnavailable(
            Exception exception,
            HttpServletRequest request) {
        return buildResponse(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Cơ sở dữ liệu tạm thời không khả dụng, vui lòng thử lại sau",
                request.getRequestURI(),
                null);
    }

    // --- EXCEPTION LỖI HỆ THỐNG GỐC (INTERNAL SERVER ERROR) ---
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleException(
            Exception exception,
            HttpServletRequest request) {
        return buildResponse(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Unexpected server error",
                request.getRequestURI(),
                null);
    }

    // --- HÀM DÙNG CHUNG ĐỂ ĐÓNG GÓI ĐỐI TƯỢNG LỖI ---
    private ResponseEntity<ErrorResponse> buildResponse(
            HttpStatus status,
            String message,
            String path,
            Map<String, String> validationErrors) {
        ErrorResponse response = new ErrorResponse();
        response.setTimestamp(LocalDateTime.now());
        response.setStatus(status.value());
        response.setError(status.getReasonPhrase());
        response.setMessage(message);
        response.setPath(path);
        response.setValidationErrors(validationErrors);
        return ResponseEntity.status(status).body(response);
    }
}
