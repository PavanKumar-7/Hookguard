package com.hookguard.exception;

public class DuplicateWebhookEventException extends RuntimeException {

    public DuplicateWebhookEventException(String message) {
        super(message);
    }
}
