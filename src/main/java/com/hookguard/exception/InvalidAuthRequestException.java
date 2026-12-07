package com.hookguard.exception;

public class InvalidAuthRequestException extends RuntimeException {

    public InvalidAuthRequestException(String message) {
        super(message);
    }
}
