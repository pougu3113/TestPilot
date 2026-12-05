package com.testpilot.dto;

public record HttpResult(int statusCode, String body, long durationMs, String contentType) {
    public HttpResult(int statusCode, String body, long durationMs) {
        this(statusCode, body, durationMs, null);
    }
}
