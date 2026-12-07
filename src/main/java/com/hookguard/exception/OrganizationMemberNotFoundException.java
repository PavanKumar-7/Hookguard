package com.hookguard.exception;

public class OrganizationMemberNotFoundException extends RuntimeException {

    public OrganizationMemberNotFoundException(Long memberId) {
        super("Organization member not found: " + memberId);
    }
}
