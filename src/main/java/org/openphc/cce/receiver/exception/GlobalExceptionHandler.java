package org.openphc.cce.receiver.exception;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(FhirParsingException.class)
    public ResponseEntity<Map<String, Object>> handleFhirParsingException(FhirParsingException ex) {
        log.error("FHIR parsing error: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of(
                "error", "FHIR_PARSING_ERROR",
                "message", ex.getMessage(),
                "timestamp", Instant.now().toString()
        ));
    }

    @ExceptionHandler(ResourceTransformException.class)
    public ResponseEntity<Map<String, Object>> handleResourceTransformException(ResourceTransformException ex) {
        log.error("Resource transform error: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT).body(Map.of(
                "error", "TRANSFORM_ERROR",
                "message", ex.getMessage(),
                "timestamp", Instant.now().toString()
        ));
    }

    @ExceptionHandler(OpenMrsClientException.class)
    public ResponseEntity<Map<String, Object>> handleOpenMrsClientException(OpenMrsClientException ex) {
        log.error("OpenMRS client error (HTTP {}): {}", ex.getStatusCode(), ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
                "error", "OPENMRS_CLIENT_ERROR",
                "message", ex.getMessage(),
                "statusCode", ex.getStatusCode(),
                "timestamp", Instant.now().toString()
        ));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleNotReadable(HttpMessageNotReadableException ex) {
        log.warn("Unreadable request body: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of(
                "error", "FHIR_PARSING_ERROR",
                "message", "Request body is missing or unreadable",
                "timestamp", Instant.now().toString()
        ));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleGenericException(Exception ex) {
        // Spring MVC's own request errors — unknown path (404), wrong method (405), unsupported media
        // type (415), missing header… — carry their status. Answering them 500 made CCE retry requests
        // that can never succeed.
        if (ex instanceof ErrorResponse er) {
            HttpStatusCode status = er.getStatusCode();
            log.warn("Request refused ({}): {}", status.value(), ex.getMessage());
            return ResponseEntity.status(status).headers(er.getHeaders()).body(Map.of(
                    "error", "REQUEST_ERROR",
                    "message", ex.getMessage() != null ? ex.getMessage() : status.toString(),
                    "timestamp", Instant.now().toString()
            ));
        }
        log.error("Unexpected error", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                "error", "INTERNAL_ERROR",
                "message", "An unexpected error occurred",
                "timestamp", Instant.now().toString()
        ));
    }
}
