package com.hookguard.exception;

public class WebhookEventNotFoundException extends RuntimeException {

    public WebhookEventNotFoundException(Long eventId) {
        super("Webhook event not found for id: " + eventId);
    }
}
