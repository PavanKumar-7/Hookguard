package com.hookguard.exception;

public class DuplicateOrganizationMemberException extends RuntimeException {

    public DuplicateOrganizationMemberException(String message) {
        super(message);
    }

    public DuplicateOrganizationMemberException(String message, Throwable cause) {
        super(message, cause);
    }
}
