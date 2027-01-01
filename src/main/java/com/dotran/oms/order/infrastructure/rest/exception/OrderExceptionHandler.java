package com.dotran.oms.order.infrastructure.rest.exception;

import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.core.logging.LogSanitizer;
import com.dotran.oms.core.rest.ErrorResponse;
import com.dotran.oms.core.rest.GlobalExceptionHandler;
import com.dotran.oms.order.application.metrics.SagaMetrics.FailureKind;
import com.dotran.oms.order.application.service.delivery.DeliveryQuotesBusyException;
import com.dotran.oms.order.application.service.delivery.DeliveryQuotesClosedException;
import com.dotran.oms.order.application.support.DbFailures;
import com.dotran.oms.order.domain.exception.CustomerCancelException;
import com.dotran.oms.order.domain.exception.StoreDecisionException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;

import java.time.Instant;

/**
 * order-service's error answers, ahead of oms-core's advice (HIGHEST_PRECEDENCE: with two advices of the same type,
 * which one runs first is otherwise undefined, and oms-core's would turn a 409 into a 422).
 * <ul>
 *   <li>Every 4xx is an {@link ErrorResponse} (Spring's own errors too, never a ProblemDetail) with a fixed message
 *       that never repeats the input, logged at INFO without a stack trace.</li>
 *   <li>409: a refused accept, reject or customer cancel, with its code (codes are API, service CLAUDE.md).</li>
 *   <li>503 ORDER_BUSY with Retry-After: 1 for a lock or statement timeout or a deadlock; any other database failure
 *       is a 500. Both log {@link DbFailures#describe} only: a database message can carry delivery data (BR-ORD-15).</li>
 *   <li>503 CHECKOUT_NOT_OPEN and DELIVERY_QUOTES_BUSY (with Retry-After) of the delivery quotes.</li>
 * </ul>
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
@Slf4j
public class OrderExceptionHandler extends GlobalExceptionHandler {

    public static final String VALIDATION_FAILED = "VALIDATION_FAILED";
    public static final String ORDER_BUSY = "ORDER_BUSY";

    @ExceptionHandler(StoreDecisionException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse storeDecision(StoreDecisionException ex, HttpServletRequest request) {
        log.info("Store decision refused: code={}", ex.getCode());
        return errorResponse(HttpStatus.CONFLICT, ex, request);
    }

    @ExceptionHandler(CustomerCancelException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse customerCancel(CustomerCancelException ex, HttpServletRequest request) {
        log.info("Customer cancel refused: code={}", ex.getCode());
        return errorResponse(HttpStatus.CONFLICT, ex, request);
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<ErrorResponse> database(RuntimeException ex, HttpServletRequest request) {
        if (DbFailures.kind(ex) == FailureKind.TRANSIENT) {
            log.warn("Database busy, answered 503: {}", DbFailures.describe(ex));
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, "1")
                    .body(body(HttpStatus.SERVICE_UNAVAILABLE, "Busy, try again", ORDER_BUSY, request));
        }
        log.error("Database failure, answered 500: {}", DbFailures.describe(ex));
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(body(HttpStatus.INTERNAL_SERVER_ERROR, "Internal Server Error", null, request));
    }

    @ExceptionHandler(DeliveryQuotesClosedException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public ErrorResponse deliveryQuotesClosed(DeliveryQuotesClosedException ex, HttpServletRequest request) {
        return body(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage(), DeliveryQuotesClosedException.CODE, request);
    }

    @ExceptionHandler(DeliveryQuotesBusyException.class)
    public ResponseEntity<ErrorResponse> deliveryQuotesBusy(DeliveryQuotesBusyException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, "1")
                .body(body(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage(), DeliveryQuotesBusyException.CODE, request));
    }

    @Override
    @ExceptionHandler(NotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ErrorResponse notFoundException(NotFoundException ex, HttpServletRequest request) {
        log.info("Not found: {}", LogSanitizer.escape(ex.getMessage()));
        return body(HttpStatus.NOT_FOUND, ex.getMessage(), null, request);
    }

    @Override
    @ExceptionHandler(ValidationException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse validationException(ValidationException ex, HttpServletRequest request) {
        log.info("Validation failed: {}", LogSanitizer.escape(ex.getMessage()));
        return body(HttpStatus.BAD_REQUEST, ex.getMessage(), VALIDATION_FAILED, request);
    }

    /** Field errors keep oms-core's errors[] ("field: message"; the messages are the constraints', not the input). */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
                                                                  HttpHeaders headers,
                                                                  HttpStatusCode status,
                                                                  WebRequest request) {
        log.info("Validation failed: {} field error(s)", ex.getBindingResult().getFieldErrorCount());
        ErrorResponse body = ErrorResponse.builder()
                .error("Validation failed")
                .errors(ex.getBindingResult().getFieldErrors().stream()
                        .map(e -> e.getField() + ": " + e.getDefaultMessage()).toList())
                .code(VALIDATION_FAILED)
                .timestamp(Instant.now())
                .status(HttpStatus.BAD_REQUEST.value())
                .path(((ServletWebRequest) request).getRequest().getRequestURI())
                .build();
        return new ResponseEntity<>(body, headers, HttpStatus.BAD_REQUEST);
    }

    /**
     * Spring's own errors (unreadable body, a path id that is not a UUID, a wrong method …) as an ErrorResponse with the
     * status's reason phrase: their messages can repeat the input, so neither the body nor the log carries them.
     */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body,
                                                             HttpHeaders headers,
                                                             HttpStatusCode statusCode,
                                                             WebRequest request) {
        if (statusCode.is5xxServerError()) {
            log.error("Request failed: {} ({})", ex.getClass().getSimpleName(), statusCode.value());
        } else {
            log.info("Request refused: {} ({})", ex.getClass().getSimpleName(), statusCode.value());
        }
        HttpStatus status = HttpStatus.resolve(statusCode.value());
        String error = status == null ? "Error" : status.getReasonPhrase();
        // Codes are API: only 400 gets one (VALIDATION_FAILED), like the service's own 404 and 500.
        String code = statusCode.value() == 400 ? VALIDATION_FAILED : null;
        ErrorResponse response = ErrorResponse.builder()
                .error(error)
                .code(code)
                .timestamp(Instant.now())
                .status(statusCode.value())
                .path(request instanceof ServletWebRequest web ? web.getRequest().getRequestURI() : null)
                .build();
        return super.handleExceptionInternal(ex, response, headers, statusCode, request);
    }

    private static ErrorResponse body(HttpStatus status, String error, String code, HttpServletRequest request) {
        return ErrorResponse.builder()
                .error(error)
                .code(code)
                .timestamp(Instant.now())
                .status(status.value())
                .path(request.getRequestURI())
                .build();
    }
}
