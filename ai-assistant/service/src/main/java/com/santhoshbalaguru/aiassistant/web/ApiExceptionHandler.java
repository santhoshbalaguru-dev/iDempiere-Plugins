package com.santhoshbalaguru.aiassistant.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClientException;

import com.santhoshbalaguru.aiassistant.chat.ConversationRegistry.ConversationAccessException;
import com.santhoshbalaguru.aiassistant.idempiere.IdempiereAuthException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(IdempiereAuthException.class)
    ProblemDetail auth(IdempiereAuthException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, e.getMessage());
    }

    @ExceptionHandler(ConversationAccessException.class)
    ProblemDetail conversation(ConversationAccessException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, e.getMessage());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, IllegalArgumentException.class,
            HttpMessageNotReadableException.class})
    ProblemDetail badRequest(Exception e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid request");
    }

    /** Connection refused, DNS failure or timeout: the upstream service is really unreachable. */
    @ExceptionHandler(ResourceAccessException.class)
    ProblemDetail unreachable(ResourceAccessException e) {
        log.warn("Upstream unreachable: {}", e.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "An upstream service (iDempiere or the AI model) is unreachable");
    }

    /** The upstream answered with an error status; log it, but keep its body out of the response. */
    @ExceptionHandler(RestClientResponseException.class)
    ProblemDetail upstreamError(RestClientResponseException e) {
        log.warn("Upstream returned {}: {}", e.getStatusCode(), e.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY,
                "An upstream service returned an error (" + e.getStatusCode().value() + ")");
    }

    @ExceptionHandler(RestClientException.class)
    ProblemDetail upstream(RestClientException e) {
        log.warn("Upstream call failed: {}", e.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "An upstream service call failed");
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> unexpected(Exception e) {
        if (e instanceof ErrorResponse er) {
            // Spring's own 4xx errors (405, 415, ...): keep their status and headers (e.g. Allow).
            return ResponseEntity.status(er.getStatusCode()).headers(er.getHeaders()).body(er.getBody());
        }
        log.error("Unhandled error", e);
        return ResponseEntity.internalServerError()
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong"));
    }
}
