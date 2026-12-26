package com.example.wallet.exception;

import com.example.wallet.dto.ErrorResponse;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(WalletNotFoundException.class)
    ResponseEntity<ErrorResponse> notFound(WalletNotFoundException e) {
        return build(HttpStatus.NOT_FOUND, "WALLET_NOT_FOUND", e.getMessage());
    }

    @ExceptionHandler(WalletAlreadyExistsException.class)
    ResponseEntity<ErrorResponse> exists(WalletAlreadyExistsException e) {
        return build(HttpStatus.CONFLICT, "WALLET_ALREADY_EXISTS", e.getMessage());
    }

    @ExceptionHandler(InsufficientBalanceException.class)
    ResponseEntity<ErrorResponse> insufficient(InsufficientBalanceException e) {
        return build(HttpStatus.UNPROCESSABLE_CONTENT, "INSUFFICIENT_BALANCE", e.getMessage());
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    ResponseEntity<ErrorResponse> idemConflict(IdempotencyConflictException e) {
        return build(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", e.getMessage());
    }

    // lock_timeout (55P03) or deadlock (40P01). Retryable by the client.
    // NOTE: 503 + Retry-After is arguably more accurate; 409 keeps to the agreed status mapping.
    @ExceptionHandler(PessimisticLockingFailureException.class)
    ResponseEntity<ErrorResponse> lockTimeout(PessimisticLockingFailureException e) {
        log.warn("lock not acquired: {}", e.getMostSpecificCause().getMessage());
        return build(HttpStatus.CONFLICT, "LOCK_TIMEOUT", "Wallet is busy, please retry");
    }

    // @Version safety net fired: some path wrote a wallet without holding the row lock.
    @ExceptionHandler(OptimisticLockingFailureException.class)
    ResponseEntity<ErrorResponse> optimistic(OptimisticLockingFailureException e) {
        log.error("optimistic lock failure (should not happen under pessimistic locking)", e);
        return build(HttpStatus.CONFLICT, "CONCURRENT_MODIFICATION", "Concurrent update, please retry");
    }

    // Any constraint not handled upstream (CHECK, FK, numeric overflow). DB caught what code missed.
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ErrorResponse> integrity(DataIntegrityViolationException e) {
        log.warn("data integrity violation: {}", e.getMostSpecificCause().getMessage());
        return build(HttpStatus.CONFLICT, "CONFLICT", "Request conflicts with current state");
    }

    @ExceptionHandler(InvalidRequestException.class)
    ResponseEntity<ErrorResponse> invalid(InvalidRequestException e) {
        return build(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class) // @Valid body
    ResponseEntity<ErrorResponse> bodyInvalid(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + ": " + f.getDefaultMessage()).collect(Collectors.joining("; "));
        return build(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", msg);
    }

    @ExceptionHandler(HandlerMethodValidationException.class) // @RequestHeader / @RequestParam constraints
    ResponseEntity<ErrorResponse> paramInvalid(HandlerMethodValidationException e) {
        // Spring 6.1+ raises this (not MethodArgumentNotValidException) when a method has param constraints,
        // so body field errors arrive here too; keep the field name in the message.
        String msg = e.getAllErrors().stream()
                .map(err -> err instanceof FieldError f ? f.getField() + ": " + f.getDefaultMessage() : err.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return build(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", msg);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class) // malformed JSON, bad UUID/number in body
    ResponseEntity<ErrorResponse> unreadable(HttpMessageNotReadableException e) {
        return build(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Malformed request body");
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ErrorResponse> missingHeader(MissingRequestHeaderException e) {
        return build(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Missing header: " + e.getHeaderName());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class) // e.g. non-UUID path variable
    ResponseEntity<ErrorResponse> typeMismatch(MethodArgumentTypeMismatchException e) {
        return build(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Invalid value for: " + e.getName());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorResponse> fallback(Exception e) throws Exception {
        // Let Spring's own HTTP errors (404 route, 405 method...) keep their status instead of becoming 500.
        if (e instanceof org.springframework.web.ErrorResponse er) {
            HttpStatusCode s = er.getStatusCode();
            return ResponseEntity.status(s).body(ErrorResponse.of("HTTP_" + s.value(), String.valueOf(er.getBody().getDetail())));
        }
        log.error("Unhandled error", e);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Unexpected error");
    }

    private static ResponseEntity<ErrorResponse> build(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(ErrorResponse.of(code, message));
    }
}
