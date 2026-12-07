package com.hookguard.exception;

public class InvalidWebhookRequestException extends RuntimeException {

    public InvalidWebhookRequestException(String message) {
        super(message);
    }
}
