package com.krikbuzz.live.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.krikbuzz.live.ai.AiRateLimitException;
import com.krikbuzz.live.auth.EmailAlreadyExistsException;
import com.krikbuzz.live.auth.InvalidCredentialsException;
import com.krikbuzz.live.chat.ChatModerationRejectedException;
import com.krikbuzz.live.chat.ChatRateLimitException;
import com.krikbuzz.live.match.MatchNotFoundException;
import com.krikbuzz.live.prediction.OverLockedException;
import com.krikbuzz.live.prediction.PredictionAlreadyExistsException;
import com.krikbuzz.live.push.PushCapacityException;
import com.krikbuzz.live.push.PushDisabledException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.putIfAbsent(error.getField(), error.getDefaultMessage());
        }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("validation_error", "Please check the highlighted fields", fieldErrors));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleUnreadableBody(HttpMessageNotReadableException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("bad_request", "Invalid request body", null));
    }

    @ExceptionHandler(EmailAlreadyExistsException.class)
    public ResponseEntity<ApiError> handleDuplicateEmail(EmailAlreadyExistsException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("email_exists", ex.getMessage(), null));
    }

    @ExceptionHandler(InvalidCredentialsException.class)
    public ResponseEntity<ApiError> handleInvalidCredentials(InvalidCredentialsException ex) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ApiError("invalid_credentials", ex.getMessage(), null));
    }

    @ExceptionHandler(PredictionAlreadyExistsException.class)
    public ResponseEntity<ApiError> handleDuplicatePrediction(PredictionAlreadyExistsException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("prediction_exists", ex.getMessage(), null));
    }

    @ExceptionHandler(OverLockedException.class)
    public ResponseEntity<ApiError> handleOverLocked(OverLockedException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("over_locked", ex.getMessage(), null));
    }

    @ExceptionHandler(ChatRateLimitException.class)
    public ResponseEntity<ApiError> handleRateLimited(ChatRateLimitException ex) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", String.valueOf(ex.getRetryAfterSeconds()))
                .body(new ApiError("rate_limited", ex.getMessage(), null));
    }

    @ExceptionHandler(AiRateLimitException.class)
    public ResponseEntity<ApiError> handleAiRateLimited(AiRateLimitException ex) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", String.valueOf(ex.getRetryAfterSeconds()))
                .body(new ApiError("rate_limited", ex.getMessage(), null));
    }

    @ExceptionHandler(ChatModerationRejectedException.class)
    public ResponseEntity<ApiError> handleModerationRejected(ChatModerationRejectedException ex) {
        return ResponseEntity.status(422)
                .body(new ApiError("moderation_rejected", ex.getMessage(), null));
    }

    @ExceptionHandler(PushDisabledException.class)
    public ResponseEntity<ApiError> handlePushDisabled(PushDisabledException ex) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ApiError("push_disabled", ex.getMessage(), null));
    }

    @ExceptionHandler(PushCapacityException.class)
    public ResponseEntity<ApiError> handlePushCapacity(PushCapacityException ex) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(new ApiError("push_capacity_reached", ex.getMessage(), null));
    }

    @ExceptionHandler(MatchNotFoundException.class)
    public ResponseEntity<ApiError> handleMatchNotFound(MatchNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("not_found", ex.getMessage(), null));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("bad_request", ex.getMessage(), null));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiError> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("bad_request", "Invalid parameter: " + ex.getName(), null));
    }

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ApiError> handleResourceNotFound(Exception ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("not_found", "Resource not found", null));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(Exception ex) {
        log.error("Unhandled server error", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ApiError("internal_error", "Something went wrong", null));
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ApiError(String error, String message, Map<String, String> fields) {
    }
}
