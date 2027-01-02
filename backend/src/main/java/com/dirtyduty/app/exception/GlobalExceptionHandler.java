package com.dirtyduty.app.exception;

import com.dirtyduty.app.dto.ApiErrorResponse;
import com.dirtyduty.app.dto.auth.AccountDeletionConflictResponse;
import com.dirtyduty.app.security.DatabaseAwayFilter;
import com.dirtyduty.app.security.RequestBodyLimitFilter;
import com.dirtyduty.app.security.SecurityEvents;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.catalina.connector.ClientAbortException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice
public class GlobalExceptionHandler {
  private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  @ExceptionHandler(AccountDeletionConflictException.class)
  public ResponseEntity<AccountDeletionConflictResponse> handleAccountDeletionConflict(
      AccountDeletionConflictException ex, HttpServletRequest request) {
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .contentType(MediaType.APPLICATION_JSON)
        .body(
            new AccountDeletionConflictResponse(
                HttpStatus.CONFLICT.value(),
                "Conflict",
                ex.getMessage(),
                request.getRequestURI(),
                OffsetDateTime.now(),
                ex.getOwnedHouseholds()));
  }

  @ExceptionHandler(ResourceNotFoundException.class)
  public ResponseEntity<ApiErrorResponse> handleResourceNotFound(
      ResourceNotFoundException ex, HttpServletRequest request) {
    return buildResponse(
        HttpStatus.NOT_FOUND, "Not Found", ex.getMessage(), request.getRequestURI());
  }

  @ExceptionHandler(RemovedSinceException.class)
  public ResponseEntity<ApiErrorResponse> handleRemovedSince(
      RemovedSinceException ex, HttpServletRequest request) {
    return buildResponse(HttpStatus.GONE, "Gone", ex.getMessage(), request.getRequestURI());
  }

  @ExceptionHandler(DuplicateResourceException.class)
  public ResponseEntity<ApiErrorResponse> handleDuplicateResource(
      DuplicateResourceException ex, HttpServletRequest request) {
    return buildResponse(HttpStatus.CONFLICT, "Conflict", ex.getMessage(), request.getRequestURI());
  }

  /** The error field carries the code the client matches on. */
  @ExceptionHandler(ChoreEditConflictException.class)
  public ResponseEntity<ApiErrorResponse> handleChoreEditConflict(
      ChoreEditConflictException ex, HttpServletRequest request) {
    return buildResponse(
        HttpStatus.CONFLICT,
        ChoreEditConflictException.CODE,
        ex.getMessage(),
        request.getRequestURI());
  }

  @ExceptionHandler(InvalidHouseholdException.class)
  public ResponseEntity<ApiErrorResponse> handleInvalidHousehold(
      InvalidHouseholdException ex, HttpServletRequest request) {
    return buildResponse(
        HttpStatus.BAD_REQUEST, "Bad Request", ex.getMessage(), request.getRequestURI());
  }

  @ExceptionHandler(InvalidHouseholdLinkException.class)
  public ResponseEntity<ApiErrorResponse> handleInvalidHouseholdLink(
      InvalidHouseholdLinkException ex, HttpServletRequest request) {
    return buildResponse(
        HttpStatus.NOT_FOUND, "Not Found", ex.getMessage(), request.getRequestURI());
  }

  @ExceptionHandler(WriteRateLimitException.class)
  public ResponseEntity<ApiErrorResponse> handleWriteRateLimit(
      WriteRateLimitException ex, HttpServletRequest request) {
    return buildResponse(
        HttpStatus.TOO_MANY_REQUESTS,
        "Too Many Requests",
        ex.getMessage(),
        request.getRequestURI());
  }

  @ExceptionHandler(HouseholdLinkRateLimitException.class)
  public ResponseEntity<ApiErrorResponse> handleHouseholdLinkRateLimit(
      HouseholdLinkRateLimitException ex, HttpServletRequest request) {
    return buildResponse(
        HttpStatus.TOO_MANY_REQUESTS,
        "Too Many Requests",
        ex.getMessage(),
        request.getRequestURI());
  }

  @ExceptionHandler(HouseholdAccessDeniedException.class)
  public ResponseEntity<ApiErrorResponse> handleHouseholdAccessDenied(
      HouseholdAccessDeniedException ex, HttpServletRequest request) {
    SecurityEvents.accessDenied(request.getRequestURI());
    return buildResponse(
        HttpStatus.FORBIDDEN, "Forbidden", ex.getMessage(), request.getRequestURI());
  }

  /** The error field carries the code the client matches on. */
  @ExceptionHandler(AgeRequirementException.class)
  public ResponseEntity<ApiErrorResponse> handleAgeRequirement(
      AgeRequirementException ex, HttpServletRequest request) {
    return buildResponse(HttpStatus.FORBIDDEN, ex.code(), ex.getMessage(), request.getRequestURI());
  }

  @ExceptionHandler(InvalidBirthMonthException.class)
  public ResponseEntity<ApiErrorResponse> handleInvalidBirthMonth(
      InvalidBirthMonthException ex, HttpServletRequest request) {
    return buildResponse(
        HttpStatus.BAD_REQUEST,
        InvalidBirthMonthException.CODE,
        ex.getMessage(),
        request.getRequestURI());
  }

  @ExceptionHandler(DataIntegrityViolationException.class)
  public ResponseEntity<ApiErrorResponse> handleDataIntegrityViolation(
      DataIntegrityViolationException ex, HttpServletRequest request) {
    return buildResponse(
        HttpStatus.CONFLICT,
        "Conflict",
        "The request conflicts with existing data.",
        request.getRequestURI());
  }

  @ExceptionHandler(InvalidCredentialsException.class)
  public ResponseEntity<ApiErrorResponse> handleInvalidCredentials(
      InvalidCredentialsException ex, HttpServletRequest request) {
    return buildResponse(
        HttpStatus.BAD_REQUEST, "Bad Request", ex.getMessage(), request.getRequestURI());
  }

  @ExceptionHandler(AuthenticationException.class)
  public ResponseEntity<ApiErrorResponse> handleAuthenticationFailure(
      AuthenticationException ex, HttpServletRequest request) {
    // The password was not checked: that is no failed sign-in.
    if (DatabaseAwayFilter.isDatabaseAway(ex)) return handleGeneralException(ex, request);
    SecurityEvents.authenticationFailed();
    return buildResponse(
        HttpStatus.UNAUTHORIZED,
        "Unauthorized",
        "Invalid email or password",
        request.getRequestURI());
  }

  @ExceptionHandler(LoginTemporarilyThrottledException.class)
  public ResponseEntity<ApiErrorResponse> handleLoginTemporarilyThrottled(
      LoginTemporarilyThrottledException ex, HttpServletRequest request) {
    SecurityEvents.loginThrottled();
    return buildResponse(
        HttpStatus.TOO_MANY_REQUESTS,
        "Too Many Requests",
        ex.getMessage(),
        request.getRequestURI());
  }

  @ExceptionHandler(PasswordHashingBusyException.class)
  public ResponseEntity<ApiErrorResponse> handlePasswordHashingBusy(
      PasswordHashingBusyException ex, HttpServletRequest request) {
    return buildResponse(
        HttpStatus.SERVICE_UNAVAILABLE,
        "Service Unavailable",
        ex.getMessage(),
        request.getRequestURI());
  }

  @ExceptionHandler(EmailVerificationRateLimitException.class)
  public ResponseEntity<ApiErrorResponse> handleEmailVerificationRateLimit(
      EmailVerificationRateLimitException ex, HttpServletRequest request) {
    return buildResponse(
        HttpStatus.TOO_MANY_REQUESTS,
        "Too Many Requests",
        ex.getMessage(),
        request.getRequestURI());
  }

  @ExceptionHandler(EmailVerificationInvalidCodeException.class)
  public ResponseEntity<ApiErrorResponse> handleEmailVerificationInvalidCode(
      EmailVerificationInvalidCodeException ex, HttpServletRequest request) {
    return buildResponse(
        HttpStatus.BAD_REQUEST, "Bad Request", ex.getMessage(), request.getRequestURI());
  }

  @ExceptionHandler(EmailVerificationUnavailableException.class)
  public ResponseEntity<ApiErrorResponse> handleEmailVerificationUnavailable(
      EmailVerificationUnavailableException ex, HttpServletRequest request) {
    return buildResponse(HttpStatus.CONFLICT, "Conflict", ex.getMessage(), request.getRequestURI());
  }

  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<ApiErrorResponse> handleMethodArgumentNotValid(
      MethodArgumentNotValidException ex, HttpServletRequest request) {
    Map<String, String> errors = new LinkedHashMap<>();
    for (FieldError fieldError : ex.getBindingResult().getFieldErrors()) {
      errors.put(fieldError.getField(), fieldError.getDefaultMessage());
    }

    String message = errors.isEmpty() ? "Validation failed." : errors.toString();
    return buildResponse(HttpStatus.BAD_REQUEST, "Bad Request", message, request.getRequestURI());
  }

  @ExceptionHandler(ConstraintViolationException.class)
  public ResponseEntity<ApiErrorResponse> handleConstraintViolation(
      ConstraintViolationException ex, HttpServletRequest request) {
    return buildResponse(
        HttpStatus.BAD_REQUEST,
        "Bad Request",
        "Request validation failed.",
        request.getRequestURI());
  }

  @ExceptionHandler(ResponseStatusException.class)
  public ResponseEntity<ApiErrorResponse> handleResponseStatus(
      ResponseStatusException ex, HttpServletRequest request) {
    HttpStatusCode status = ex.getStatusCode();
    String error = status.is4xxClientError() ? "Request Failed" : "Request Error";
    String message =
        ex.getReason() == null ? "The request could not be completed." : ex.getReason();
    return ResponseEntity.status(status)
        .contentType(MediaType.APPLICATION_JSON)
        .body(
            new ApiErrorResponse(
                status.value(), error, message, request.getRequestURI(), OffsetDateTime.now()));
  }

  /** A method the endpoint doesn't offer (e.g. DELETE on a list) is the client's mistake: 405. */
  @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
  public ResponseEntity<ApiErrorResponse> handleMethodNotSupported(
      org.springframework.web.HttpRequestMethodNotSupportedException ex,
      HttpServletRequest request) {
    ResponseEntity<ApiErrorResponse> response =
        buildResponse(
            HttpStatus.METHOD_NOT_ALLOWED,
            "Method Not Allowed",
            "This action isn't available.",
            request.getRequestURI());
    return ex.getSupportedHttpMethods() == null
        ? response
        : ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
            .allow(ex.getSupportedHttpMethods().toArray(org.springframework.http.HttpMethod[]::new))
            .contentType(MediaType.APPLICATION_JSON)
            .body(response.getBody());
  }

  /** A path nothing serves (e.g. a removed endpoint) is a 404, not a server error. */
  @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
  public ResponseEntity<ApiErrorResponse> handleNoResource(HttpServletRequest request) {
    return buildResponse(
        HttpStatus.NOT_FOUND, "Not Found", "This page isn't available.", request.getRequestURI());
  }

  /**
   * A body that isn't valid JSON for the endpoint (bad syntax, an unknown enum value, a wrong type)
   * or a malformed/missing parameter is the client's mistake: 400, with no parser detail echoed.
   */
  @ExceptionHandler({
    org.springframework.http.converter.HttpMessageNotReadableException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
    org.springframework.web.bind.MissingServletRequestParameterException.class
  })
  public ResponseEntity<ApiErrorResponse> handleUnreadableRequest(
      Exception ex, HttpServletRequest request) {
    for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
      if (cause instanceof RequestBodyLimitFilter.BodyTooLargeException) {
        return buildResponse(
            HttpStatus.CONTENT_TOO_LARGE,
            "Payload Too Large",
            "The request is too large.",
            request.getRequestURI());
      }
    }
    return buildResponse(
        HttpStatus.BAD_REQUEST,
        "Bad Request",
        "The request couldn't be read.",
        request.getRequestURI());
  }

  /** A body in a format the endpoint doesn't take (it takes JSON): 415. */
  @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
  public ResponseEntity<ApiErrorResponse> handleUnsupportedMediaType(HttpServletRequest request) {
    return buildResponse(
        HttpStatus.UNSUPPORTED_MEDIA_TYPE,
        "Unsupported Media Type",
        "Send this request as JSON.",
        request.getRequestURI());
  }

  /**
   * An Accept header that isn't one, or that asks for something other than JSON: 406. Without a
   * body, which the caller couldn't take either.
   */
  @ExceptionHandler(org.springframework.web.HttpMediaTypeNotAcceptableException.class)
  public ResponseEntity<Void> handleNotAcceptable() {
    return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).build();
  }

  @ExceptionHandler(Exception.class)
  public ResponseEntity<ApiErrorResponse> handleGeneralException(
      Exception ex, HttpServletRequest request) {
    if (isClosedConnection(ex)) {
      // The browser went away while its answer was being written: nobody is left to tell.
      log.debug(
          "{} {}: the client closed the connection", request.getMethod(), request.getRequestURI());
      return null;
    }
    if (DatabaseAwayFilter.isDatabaseAway(ex)) {
      DatabaseAwayFilter.logAway(log, request, ex);
      return buildResponse(
          HttpStatus.SERVICE_UNAVAILABLE,
          "Service Unavailable",
          "DirtyDuty can't be reached right now.",
          request.getRequestURI());
    }
    log.error("Unhandled exception for {} {}", request.getMethod(), request.getRequestURI(), ex);
    return buildResponse(
        HttpStatus.INTERNAL_SERVER_ERROR,
        "Internal Server Error",
        "An unexpected error occurred.",
        request.getRequestURI());
  }

  /**
   * By the types that only the browser's own connection raises, so a broken connection to the
   * database or the mail server stays an error.
   */
  private static boolean isClosedConnection(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof AsyncRequestNotUsableException
          || cause instanceof ClientAbortException) {
        return true;
      }
    }
    return false;
  }

  private ResponseEntity<ApiErrorResponse> buildResponse(
      HttpStatus status, String error, String message, String path) {
    ApiErrorResponse body =
        new ApiErrorResponse(status.value(), error, message, path, OffsetDateTime.now());

    // Named here, so a refusal keeps its status whatever format the caller asked for.
    return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
  }
}
