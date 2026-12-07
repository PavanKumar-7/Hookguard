package com.hookguard.exception;

public class InvalidWebhookSignatureException extends RuntimeException {

    public InvalidWebhookSignatureException() {
        super("Missing or invalid webhook signature");
    }
}
