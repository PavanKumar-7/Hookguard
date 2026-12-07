package com.hookguard.exception;

import com.hookguard.dto.ApiErrorResponse;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(EndpointNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleEndpointNotFound(EndpointNotFoundException ex) {
        return buildError(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(WebhookEventNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleWebhookEventNotFound(WebhookEventNotFoundException ex) {
        return buildError(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(OrganizationMemberNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleOrganizationMemberNotFound(OrganizationMemberNotFoundException ex) {
        return buildError(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(UserNotFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleUserNotFound(UserNotFoundException ex) {
        return buildError(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(DuplicateOrganizationMemberException.class)
    public ResponseEntity<ApiErrorResponse> handleDuplicateOrganizationMember(DuplicateOrganizationMemberException ex) {
        return buildError(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(LastOrganizationOwnerException.class)
    public ResponseEntity<ApiErrorResponse> handleLastOrganizationOwner(LastOrganizationOwnerException ex) {
        return buildError(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(OrganizationNotEmptyException.class)
    public ResponseEntity<ApiErrorResponse> handleOrganizationNotEmpty(OrganizationNotEmptyException ex) {
        return buildError(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(InvalidDestinationUrlException.class)
    public ResponseEntity<ApiErrorResponse> handleInvalidDestinationUrl(InvalidDestinationUrlException ex) {
        return buildError(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(DeliveryNotEligibleException.class)
    public ResponseEntity<ApiErrorResponse> handleDeliveryNotEligible(DeliveryNotEligibleException ex) {
        return buildError(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(EndpointInactiveException.class)
    public ResponseEntity<ApiErrorResponse> handleEndpointInactive(EndpointInactiveException ex) {
        return buildError(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(DuplicateWebhookEventException.class)
    public ResponseEntity<ApiErrorResponse> handleDuplicateEvent(DuplicateWebhookEventException ex) {
        return buildError(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(InvalidWebhookRequestException.class)
    public ResponseEntity<ApiErrorResponse> handleInvalidRequest(InvalidWebhookRequestException ex) {
        return buildError(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(InvalidQueryParameterException.class)
    public ResponseEntity<ApiErrorResponse> handleInvalidQueryParameter(InvalidQueryParameterException ex) {
        return buildError(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(PayloadTooLargeException.class)
    public ResponseEntity<ApiErrorResponse> handlePayloadTooLarge(PayloadTooLargeException ex) {
        return buildError(HttpStatus.PAYLOAD_TOO_LARGE, ex.getMessage());
    }

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<ApiErrorResponse> handleRateLimitExceeded(RateLimitExceededException ex) {
        ApiErrorResponse error = new ApiErrorResponse(
                HttpStatus.TOO_MANY_REQUESTS.value(),
                HttpStatus.TOO_MANY_REQUESTS.getReasonPhrase(),
                ex.getMessage(),
                Instant.now()
        );
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(org.springframework.http.HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()))
                .body(error);
    }

    @ExceptionHandler(DuplicateEmailException.class)
    public ResponseEntity<ApiErrorResponse> handleDuplicateEmail(DuplicateEmailException ex) {
        return buildError(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(InvalidAuthRequestException.class)
    public ResponseEntity<ApiErrorResponse> handleInvalidAuthRequest(InvalidAuthRequestException ex) {
        return buildError(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(InvalidOrganizationContextException.class)
    public ResponseEntity<ApiErrorResponse> handleInvalidOrganizationContext(InvalidOrganizationContextException ex) {
        return buildError(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(InvalidOrganizationInvitationException.class)
    public ResponseEntity<ApiErrorResponse> handleInvalidOrganizationInvitation(InvalidOrganizationInvitationException ex) {
        return buildError(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(InvitationCreationDisabledException.class)
    public ResponseEntity<ApiErrorResponse> handleInvitationCreationDisabled(InvitationCreationDisabledException ex) {
        return buildError(HttpStatus.FORBIDDEN, ex.getMessage());
    }

    @ExceptionHandler(InsufficientAuthenticationException.class)
    public ResponseEntity<ApiErrorResponse> handleInsufficientAuthentication(InsufficientAuthenticationException ex) {
        return buildError(HttpStatus.UNAUTHORIZED, "Authentication required");
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiErrorResponse> handleAuthenticationException(AuthenticationException ex) {
        return buildError(HttpStatus.UNAUTHORIZED, "Invalid email or password");
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiErrorResponse> handleAccessDenied(AccessDeniedException ex) {
        return buildError(HttpStatus.FORBIDDEN, "Access denied");
    }

    @ExceptionHandler(RequestRejectedException.class)
    public ResponseEntity<ApiErrorResponse> handleRequestRejected(RequestRejectedException ex) {
        return buildError(HttpStatus.BAD_REQUEST, "Invalid HTTP request");
    }

    @ExceptionHandler(InvalidWebhookSignatureException.class)
    public ResponseEntity<ApiErrorResponse> handleInvalidSignature(InvalidWebhookSignatureException ex) {
        return buildError(HttpStatus.UNAUTHORIZED, ex.getMessage());
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiErrorResponse> handleMissingHeader(MissingRequestHeaderException ex) {
        return buildError(HttpStatus.BAD_REQUEST, "Missing required header: " + ex.getHeaderName());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return buildError(HttpStatus.BAD_REQUEST, "Invalid value for parameter: " + ex.getName());
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiErrorResponse> handleMediaTypeNotSupported(HttpMediaTypeNotSupportedException ex) {
        return buildError(HttpStatus.UNSUPPORTED_MEDIA_TYPE, ex.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiErrorResponse> handleMethodArgumentNotValid(MethodArgumentNotValidException ex) {
        List<String> errors = new ArrayList<>();
        ex.getBindingResult()
                .getFieldErrors()
                .stream()
                .sorted(Comparator.comparing(FieldError::getField)
                        .thenComparing(err -> Objects.toString(err.getDefaultMessage(), "")))
                .forEach(fieldError -> errors.add(formatFieldError(fieldError.getField(), fieldError.getDefaultMessage())));

        ex.getBindingResult()
                .getGlobalErrors()
                .stream()
                .map(ObjectError::getDefaultMessage)
                .filter(msg -> msg != null && !msg.isBlank())
                .sorted()
                .forEach(errors::add);

        String message = errors.isEmpty() ? "Request validation failed" : String.join("; ", errors);
        return buildError(HttpStatus.BAD_REQUEST, message);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiErrorResponse> handleMessageNotReadable(HttpMessageNotReadableException ex) {
        return buildError(HttpStatus.BAD_REQUEST, "Malformed or unreadable JSON request body");
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiErrorResponse> handleConstraintViolation(ConstraintViolationException ex) {
        List<String> errors = ex.getConstraintViolations()
                .stream()
                .map(this::formatConstraintViolation)
                .sorted()
                .toList();
        String message = errors.isEmpty() ? "Request validation failed" : String.join("; ", errors);
        return buildError(HttpStatus.BAD_REQUEST, message);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiErrorResponse> handleMissingRequestParameter(MissingServletRequestParameterException ex) {
        return buildError(HttpStatus.BAD_REQUEST, "Missing required parameter: " + ex.getParameterName());
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiErrorResponse> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        String message = ex.getMethod() != null
                ? "HTTP method '" + ex.getMethod() + "' is not supported for this endpoint"
                : "HTTP method is not supported for this endpoint";
        return buildError(HttpStatus.METHOD_NOT_ALLOWED, message);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiErrorResponse> handleNoResourceFound(NoResourceFoundException ex) {
        return buildError(HttpStatus.NOT_FOUND, "Resource not found");
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiErrorResponse> handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        if (isUniqueConstraintViolation(ex)) {
            log.warn("Data integrity conflict encountered");
            return buildError(HttpStatus.CONFLICT, "Request conflicts with an existing resource");
        }
        log.error("Database persistence error", ex);
        return buildError(HttpStatus.INTERNAL_SERVER_ERROR, "A database persistence error occurred");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> handleUnexpectedException(Exception ex) {
        log.error("Unhandled exception during request processing", ex);
        return buildError(HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected internal error occurred");
    }

    private String formatConstraintViolation(ConstraintViolation<?> violation) {
        String field = extractLeafPropertyName(violation.getPropertyPath());
        return formatFieldError(field, violation.getMessage());
    }

    private String formatFieldError(String field, String defaultMessage) {
        String safeMessage = (defaultMessage == null || defaultMessage.isBlank()) ? "invalid value" : defaultMessage;
        if (field == null || field.isBlank()) {
            return safeMessage;
        }
        return field + ": " + safeMessage;
    }

    private String extractLeafPropertyName(Path propertyPath) {
        if (propertyPath == null) {
            return null;
        }
        String leaf = null;
        for (Path.Node node : propertyPath) {
            if (node.getName() != null && !node.getName().isBlank()) {
                leaf = node.getName();
            }
        }
        return leaf;
    }

    private boolean isUniqueConstraintViolation(DataIntegrityViolationException ex) {
        Throwable current = ex;
        int depth = 0;
        while (current != null && depth < 20) {
            if (current instanceof org.hibernate.exception.ConstraintViolationException hibernateCve) {
                if (hibernateCve.getKind() == org.hibernate.exception.ConstraintViolationException.ConstraintKind.UNIQUE
                        || "23505".equals(hibernateCve.getSQLState())) {
                    return true;
                }
            }
            if (current instanceof SQLException sqlEx && "23505".equals(sqlEx.getSQLState())) {
                return true;
            }
            current = current.getCause();
            depth++;
        }
        return false;
    }

    private ResponseEntity<ApiErrorResponse> buildError(HttpStatus status, String message) {
        ApiErrorResponse error = new ApiErrorResponse(
                status.value(),
                status.getReasonPhrase(),
                message,
                Instant.now()
        );
        return ResponseEntity.status(status).body(error);
    }
}
