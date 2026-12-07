package com.hookguard.entity;

public enum WebhookEventStatus {
    PENDING,
    PROCESSING,
    RETRYING,
    DELIVERED,
    DEAD_LETTER
}
