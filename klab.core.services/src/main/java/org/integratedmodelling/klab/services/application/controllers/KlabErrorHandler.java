package org.integratedmodelling.klab.services.application.controllers;

import jakarta.servlet.http.HttpServletRequest;
import org.integratedmodelling.klab.api.services.runtime.objects.SourceExport;
import org.integratedmodelling.klab.api.services.runtime.objects.TwinComposition;
import org.integratedmodelling.klab.api.utils.Utils;
import org.integratedmodelling.klab.services.application.ServiceNetworkedInstance;
import org.integratedmodelling.klab.services.application.security.ServiceAuthorizationManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.servlet.NoHandlerFoundException;

@ControllerAdvice
public class KlabErrorHandler {

  @Autowired ServiceNetworkedInstance<?> service;

  @Autowired ServiceAuthorizationManager scopeManager;

  @ExceptionHandler(NoHandlerFoundException.class)
  @ResponseStatus(HttpStatus.NOT_FOUND)
  public @ResponseBody ResponseEntity<ErrorResponse> handleNoMethodException(
      HttpServletRequest request, NoHandlerFoundException ex) {
    ErrorResponse errorResponse =
        ErrorResponse.create(ex, HttpStatus.NOT_FOUND, Utils.Exceptions.stackTrace(ex));
    return ResponseEntity.status(HttpStatus.NOT_FOUND)
        .contentType(MediaType.APPLICATION_JSON)
        .body(errorResponse);
  }

  @ExceptionHandler(ErrorResponseException.class)
  public ResponseEntity<ProblemDetail> handleStatusException(ErrorResponseException ex) {
    return ResponseEntity.status(ex.getStatusCode())
        .headers(ex.getHeaders())
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(ex.getBody());
  }

  @ExceptionHandler(org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException.class)
  public ResponseEntity<ProblemDetail> handleAuthorizationException(
      org.integratedmodelling.klab.api.exceptions.KlabAuthorizationException ex) {
    return ResponseEntity.status(HttpStatus.FORBIDDEN)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, "Access denied"));
  }

  @ExceptionHandler(Throwable.class)
  public @ResponseBody ResponseEntity<ErrorResponse> handleDefaultException(Throwable ex) {
    org.integratedmodelling.common.services.client.ResolverRequestSizeDiagnostics.reportConstraint(
        ex);
    org.integratedmodelling.common.logging.Logging.INSTANCE.error(
        ex, "Unhandled service request failure");
    ErrorResponse errorResponse =
        ErrorResponse.create(ex, HttpStatus.INTERNAL_SERVER_ERROR, Utils.Exceptions.stackTrace(ex));
    // Binary exports accept only their requested image/data format. Errors still need a JSON
    // representation, otherwise negotiation fails and the error dispatch masks the real failure.
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .contentType(MediaType.APPLICATION_JSON)
        .body(errorResponse);
  }

  @ExceptionHandler(SourceExport.Failure.class)
  public ResponseEntity<ProblemDetail> exportFailure(SourceExport.Failure failure) {
    var status = switch (failure.reason) {
      case INVALID -> HttpStatus.BAD_REQUEST;
      case FORBIDDEN -> HttpStatus.FORBIDDEN;
      case NOT_FOUND -> HttpStatus.NOT_FOUND;
      case GENERATION -> HttpStatus.CONFLICT;
      case EXPIRED -> HttpStatus.GONE;
      case LEASE_LIMIT -> HttpStatus.TOO_MANY_REQUESTS;
      case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
      case PROFILE, SELECTION, TOO_LARGE -> HttpStatus.UNPROCESSABLE_ENTITY;
    };
    return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
        .body(ProblemDetail.forStatusAndDetail(status, failure.reason.name()));
  }

  @ExceptionHandler(TwinComposition.Conflict.class)
  public ResponseEntity<ProblemDetail> compositionConflict(TwinComposition.Conflict failure) {
    return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(CacheControl.noStore())
        .body(ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, failure.getMessage()));
  }

  @ExceptionHandler(org.integratedmodelling.common.services.federation.FederationHttp.Failure.class)
  public ResponseEntity<ProblemDetail> federationAuthority(org.integratedmodelling.common.services.federation.FederationHttp.Failure failure) {
    var status = switch (failure.status) {
      case 401,403 -> HttpStatus.FORBIDDEN;
      case 404 -> HttpStatus.NOT_FOUND;
      case 409 -> HttpStatus.CONFLICT;
      case 410 -> HttpStatus.GONE;
      case 429 -> HttpStatus.TOO_MANY_REQUESTS;
      default -> HttpStatus.SERVICE_UNAVAILABLE;
    };
    return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
        .body(ProblemDetail.forStatusAndDetail(status,"The federation authority declined the operation"));
  }

  @ExceptionHandler(TwinComposition.Pending.class)
  public ResponseEntity<ProblemDetail> compositionPending(TwinComposition.Pending pending) {
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
        .header("Retry-After", "1")
        .body(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, pending.getMessage()));
  }
}
