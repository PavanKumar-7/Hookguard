package com.hookguard.exception;

public class EndpointNotFoundException extends RuntimeException {

    public EndpointNotFoundException(Long endpointId) {
        super("Webhook endpoint not found for id: " + endpointId);
    }
}
