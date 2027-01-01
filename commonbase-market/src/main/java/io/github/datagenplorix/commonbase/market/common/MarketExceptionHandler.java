package io.github.datagenplorix.commonbase.market.common;

import java.security.Principal;
import java.util.stream.Collectors;
import java.util.UUID;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import io.github.datagenplorix.commonbase.engine.QueryError;
import io.github.datagenplorix.commonbase.engine.QueryException;
import io.github.datagenplorix.commonbase.system.audit.AuditEvent;
import io.github.datagenplorix.commonbase.system.audit.AuditResult;
import io.github.datagenplorix.commonbase.system.audit.AuditService;
import io.github.datagenplorix.commonbase.system.security.ApiError;
import io.github.datagenplorix.commonbase.system.security.BadRequestException;
import io.github.datagenplorix.commonbase.system.security.ConflictException;
import io.github.datagenplorix.commonbase.system.security.ClientIpResolver;
import io.github.datagenplorix.commonbase.system.security.ForbiddenException;
import io.github.datagenplorix.commonbase.system.security.NotFoundException;

/**
 * Maps failures of every controller in the market module to the uniform
 * {@code {error, message}} body.
 *
 * <p>Data access during product delivery is delegated to the analytics module
 * and the Phase 5 engine: engine failures arrive as {@link QueryException}
 * with an already sanitized message (no credentials, bound parameter values or
 * result data). They are mapped exactly like the analytics endpoints: invalid
 * requests 400, column policy denials 403, unavailable data sources/masking
 * configuration 409 and execution/export failures 500. Data policy audit rows
 * ({@code POLICY_DENY}/{@code POLICY_MASK}) and the engine QUERY/EXPORT rows
 * are written by the engine, never here.</p>
 *
 * <p>Access-denied exceptions raised by method security are intentionally not
 * handled so Spring Security keeps returning 403 for missing API authorities.</p>
 *
 * <p>Malformed delivery requests (unreadable JSON body, wrong body field types
 * or an invalid product UUID in a {@code /query} or {@code /export} path) fail
 * in argument resolution before the delivery service runs. The handler records
 * a {@code MKT_DELIVERY_QUERY}/{@code MKT_DELIVERY_EXPORT} failed audit row
 * with reason {@code malformed_request} for those requests, without copying
 * the raw malformed input into the audit detail. Business validation and engine
 * failures are audited by the delivery service/engine as before.</p>
 */
@RestControllerAdvice(basePackages = "io.github.datagenplorix.commonbase.market")
public class MarketExceptionHandler {

    private static final String DELIVERY_ACTION_QUERY = "MKT_DELIVERY_QUERY";
    private static final String DELIVERY_ACTION_EXPORT = "MKT_DELIVERY_EXPORT";
    private static final String PRODUCT_PATH_PREFIX = "/api/v1/market/products/";

    private final AuditService auditService;
    private final ClientIpResolver clientIpResolver;

    public MarketExceptionHandler(AuditService auditService, ClientIpResolver clientIpResolver) {
        this.auditService = auditService;
        this.clientIpResolver = clientIpResolver;
    }

    @ExceptionHandler(BadRequestException.class)
    public ResponseEntity<ApiError> handleBadRequest(BadRequestException exception) {
        return badRequest(exception.getMessage());
    }

    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<ApiError> handleNotFound(NotFoundException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("not_found", exception.getMessage()));
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ApiError> handleConflict(ConflictException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("conflict", exception.getMessage()));
    }

    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<ApiError> handleForbidden(ForbiddenException exception) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ApiError("forbidden", exception.getMessage()));
    }

    @ExceptionHandler(QueryException.class)
    public ResponseEntity<ApiError> handleQuery(QueryException exception) {
        String message = exception.getMessage();
        return switch (exception.code()) {
            case INVALID_REQUEST, INVALID_SQL, UNSUPPORTED_ENGINE, DRIVER_UNAVAILABLE, TIMEOUT, CANCELLED ->
                    badRequest(message);
            case PERMISSION_DENIED -> ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(new ApiError("forbidden", message));
            case DATA_SOURCE_UNAVAILABLE, MASKING_FAILED -> ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(new ApiError("conflict", message));
            case CONNECTION_FAILED, EXECUTION_FAILED, EXPORT_FAILED -> ResponseEntity
                    .status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(new ApiError("query_failed", message));
        };
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleMethodArgumentNotValid(MethodArgumentNotValidException exception) {
        String message = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .distinct()
                .collect(Collectors.joining("; "));
        return badRequest(message.isBlank() ? "request validation failed" : message);
    }

    @ExceptionHandler(BindException.class)
    public ResponseEntity<ApiError> handleBind(BindException exception) {
        String message = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .distinct()
                .collect(Collectors.joining("; "));
        return badRequest(message.isBlank() ? "request validation failed" : message);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleUnreadableBody(
            HttpMessageNotReadableException exception, HttpServletRequest request) {
        auditMalformedDelivery(request);
        return badRequest("request body is missing or malformed");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiError> handleTypeMismatch(
            MethodArgumentTypeMismatchException exception, HttpServletRequest request) {
        if ("id".equals(exception.getName())) {
            auditMalformedDelivery(request);
        }
        return badRequest("invalid value for parameter '" + exception.getName() + "'");
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiError> handleMissingParameter(MissingServletRequestParameterException exception) {
        return badRequest("missing request parameter '" + exception.getParameterName() + "'");
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiError> handleConstraintViolation(ConstraintViolationException exception) {
        String message = exception.getConstraintViolations().stream()
                .map(ConstraintViolation::getMessage)
                .distinct()
                .collect(Collectors.joining("; "));
        return badRequest(message.isBlank() ? "request validation failed" : message);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ApiError> handleMethodValidation(HandlerMethodValidationException exception) {
        return badRequest("request validation failed");
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ApiError> handleOptimisticLock(ObjectOptimisticLockingFailureException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("conflict", "resource was modified concurrently; retry the request"));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiError> handleDataIntegrityViolation(DataIntegrityViolationException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("conflict", "data conflict"));
    }

    private static ResponseEntity<ApiError> badRequest(String message) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiError("bad_request", message));
    }

    /**
     * Records a failed delivery audit for a request that failed argument
     * resolution on a delivery endpoint. Only the endpoint kind, the valid
     * product UUID (when parseable) and the stable {@code malformed_request}
     * reason are recorded; malformed raw input, field values and SQL are never
     * copied into the detail, and the invalid path segment is not logged.
     */
    private void auditMalformedDelivery(HttpServletRequest request) {
        if (request == null) {
            return;
        }
        String uri = request.getRequestURI();
        if (uri == null || !uri.startsWith(PRODUCT_PATH_PREFIX)) {
            return;
        }
        String rest = uri.substring(PRODUCT_PATH_PREFIX.length());
        int slash = rest.indexOf('/');
        if (slash <= 0) {
            return;
        }
        String endpoint = rest.substring(slash + 1);
        String action;
        if ("query".equals(endpoint)) {
            action = DELIVERY_ACTION_QUERY;
        } else if ("export".equals(endpoint)) {
            action = DELIVERY_ACTION_EXPORT;
        } else {
            return;
        }
        UUID productId = tryParseUuid(rest.substring(0, slash));
        String actor = "anonymous";
        Principal principal = request.getUserPrincipal();
        if (principal != null && principal.getName() != null && !principal.getName().isBlank()) {
            actor = principal.getName();
        }
        String detail = "productId=" + (productId == null ? "invalid" : productId.toString())
                + "; reason=malformed_request";
        auditService.record(new AuditEvent(
                actor,
                action,
                "product",
                productId == null ? null : productId.toString(),
                AuditResult.FAILED,
                request.getHeader("X-Request-Id"),
                clientIpResolver.resolve(request),
                detail));
    }

    private static UUID tryParseUuid(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (RuntimeException exception) {
            return null;
        }
    }
}
