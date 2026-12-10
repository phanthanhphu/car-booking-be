package org.bsl.carbooking.exception;

import org.bsl.carbooking.dto.Dtos.ApiError;
import org.springframework.http.*;
import org.springframework.web.ErrorResponse;
import org.springframework.security.access.AccessDeniedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import java.time.LocalDateTime;
import java.util.List;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    @ExceptionHandler(AppException.class)
    ResponseEntity<ApiError> handleApp(AppException ex){
        return ResponseEntity.status(ex.getStatus()).body(new ApiError(ex.getCode(),ex.getMessage(),LocalDateTime.now(),List.of()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException ex){
        List<String> details=ex.getBindingResult().getFieldErrors().stream().map(e->e.getField()+": "+e.getDefaultMessage()).toList();
        return ResponseEntity.badRequest().body(new ApiError("VALIDATION_ERROR","Invalid request data.",LocalDateTime.now(),details));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ApiError> handleDataIntegrity(DataIntegrityViolationException ex){
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiError("DATA_CONFLICT","This request conflicts with existing data or violates a constraint.",LocalDateTime.now(),List.of()));
    }


    @ExceptionHandler(OptimisticLockingFailureException.class)
    ResponseEntity<ApiError> handleOptimisticLock(OptimisticLockingFailureException ex){
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiError("CONCURRENT_UPDATE","This information was updated by another user. Refresh and try again.",LocalDateTime.now(),List.of()));
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> handleDenied(AccessDeniedException ex){
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ApiError("FORBIDDEN","Insufficient permission.",LocalDateTime.now(),List.of()));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> handleOther(Exception ex, HttpServletRequest request){
        // Preserve status codes of Spring MVC errors, including unmapped routes.
        // Do not expose stack traces or exception details to clients.
        if (ex instanceof ErrorResponse error && error.getStatusCode().is4xxClientError()) {
            int status = error.getStatusCode().value();
            String code = switch (status) {
                case 400 -> "BAD_REQUEST";
                case 404 -> "NOT_FOUND";
                case 405 -> "METHOD_NOT_ALLOWED";
                case 415 -> "UNSUPPORTED_MEDIA_TYPE";
                default -> "REQUEST_ERROR";
            };
            String message = switch (status) {
                case 404 -> "API endpoint or resource not found.";
                case 405 -> "HTTP method not supported.";
                case 415 -> "Unsupported request media type.";
                default -> "The request could not be processed.";
            };
            log.warn("HTTP {} for {} {} ({})", status, request.getMethod(), request.getRequestURI(), ex.getClass().getSimpleName());
            return ResponseEntity.status(error.getStatusCode()).headers(error.getHeaders())
                    .body(new ApiError(code,message,LocalDateTime.now(),List.of()));
        }
        log.error("Unhandled exception for {} {}", request.getMethod(), request.getRequestURI(), ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(new ApiError("INTERNAL_ERROR","An unexpected server error occurred.",LocalDateTime.now(),List.of()));
    }
}
