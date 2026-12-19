package com.devbuddy.llm;

/**
 * Thrown when communication with the local LLM backend fails or returns an error status.
 */
public class LlmClientException extends RuntimeException {

    private final int statusCode;

    public LlmClientException(String message) {
        super(message);
        this.statusCode = -1;
    }

    public LlmClientException(String message, int statusCode) {
        super(message);
        this.statusCode = statusCode;
    }

    public LlmClientException(String message, Throwable cause) {
        super(message, cause);
        this.statusCode = -1;
    }

    public int getStatusCode() {
        return statusCode;
    }
}
