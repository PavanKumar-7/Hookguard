package com.hookguard.exception;

public class EndpointInactiveException extends RuntimeException {

    public EndpointInactiveException(Long endpointId) {
        super("Webhook endpoint is inactive for id: " + endpointId);
    }
}
