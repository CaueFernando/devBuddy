package com.devbuddy.api;

import com.devbuddy.llm.LlmClientException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * Translates API exceptions into structured JSON responses (or plain text for SSE clients)
 * for the DevBuddy Web UI.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<?> handleBadRequest(IllegalArgumentException ex, HttpServletRequest request) {
        return buildResponse(
                HttpStatus.BAD_REQUEST,
                "bad_request",
                ex.getMessage() == null ? "Requisição inválida." : ex.getMessage(),
                request
        );
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<?> handleConflict(IllegalStateException ex, HttpServletRequest request) {
        return buildResponse(
                HttpStatus.CONFLICT,
                "conflict",
                ex.getMessage() == null ? "Estado inválido." : ex.getMessage(),
                request
        );
    }

    @ExceptionHandler(LlmClientException.class)
    public ResponseEntity<?> handleLlmError(LlmClientException ex, HttpServletRequest request) {
        return buildResponse(
                HttpStatus.BAD_GATEWAY,
                "llm_error",
                ex.getMessage() == null ? "Erro no servidor LLM." : ex.getMessage(),
                request
        );
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> handleGeneric(Exception ex, HttpServletRequest request) {
        return buildResponse(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "internal_error",
                ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage(),
                request
        );
    }

    private ResponseEntity<?> buildResponse(
            HttpStatus status,
            String error,
            String message,
            HttpServletRequest request
    ) {
        String accept = request == null ? "" : String.valueOf(request.getHeader(HttpHeaders.ACCEPT));
        String lowerAccept = accept.toLowerCase();
        boolean isSseOnly = lowerAccept.contains(MediaType.TEXT_EVENT_STREAM_VALUE)
                && !lowerAccept.contains(MediaType.APPLICATION_JSON_VALUE)
                && !lowerAccept.contains("*/*");

        if (isSseOnly) {
            return ResponseEntity.status(status)
                    .contentType(MediaType.TEXT_PLAIN)
                    .body(message);
        }

        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "error", error,
                        "message", message
                ));
    }
}
