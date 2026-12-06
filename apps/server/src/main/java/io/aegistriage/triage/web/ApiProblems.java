package io.aegistriage.triage.web;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
@Profile("db")
class ApiProblems extends ResponseEntityExceptionHandler {

    static final String REQUEST_ID = ApiProblems.class.getName() + ".requestId";
    private static final Logger LOG = LoggerFactory.getLogger(ApiProblems.class);

    static ProblemDetail problem(ApiFailure.Reason reason, Object requestId) {

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatusCode.valueOf(reason.status), reason.detail);
        problem.setType(URI.create("urn:aegis-triage:problem:" + reason.code.toLowerCase(java.util.Locale.ROOT)));
        problem.setTitle(reason.code);
        problem.setInstance(URI.create("/api/v1/triage/events"));
        problem.setProperty("code", reason.code);
        problem.setProperty("requestId", requestId == null ? UUID.randomUUID().toString() : requestId);
        if (reason.status >= 500) {
            LOG.error("triage requestId={} code={}", problem.getProperties().get("requestId"), reason.code);
        } else {
            LOG.warn("triage requestId={} code={}", problem.getProperties().get("requestId"), reason.code);
        }
        return problem;
    }

    @ExceptionHandler(ApiFailure.class)
    ResponseEntity<ProblemDetail> failure(ApiFailure exception, HttpServletRequest request) {

        return response(exception.reason, request.getAttribute(REQUEST_ID));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ProblemDetail> storageFailure(RuntimeException exception, HttpServletRequest request) {

        return response(ApiFailure.Reason.UNAVAILABLE, request.getAttribute(REQUEST_ID));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> unexpected(Exception exception, HttpServletRequest request) {

        return response(ApiFailure.Reason.INTERNAL, request.getAttribute(REQUEST_ID));
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception exception, Object body,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {

        ApiFailure.Reason reason = switch (status.value()) {
            case 404 -> ApiFailure.Reason.NOT_FOUND;
            case 405 -> ApiFailure.Reason.METHOD;
            case 413 -> ApiFailure.Reason.TOO_LARGE;
            case 415 -> ApiFailure.Reason.MEDIA;
            default -> status.is5xxServerError() ? ApiFailure.Reason.INTERNAL : ApiFailure.Reason.INVALID;
        };
        ProblemDetail problem = problem(reason, request.getAttribute(REQUEST_ID, WebRequest.SCOPE_REQUEST));
        problem.setStatus(status.value());
        return ResponseEntity.status(status).headers(headers).body(problem);
    }

    private ResponseEntity<ProblemDetail> response(ApiFailure.Reason reason, Object requestId) {

        return ResponseEntity.status(reason.status).body(problem(reason, requestId));
    }
}
