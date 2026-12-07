package com.hookguard.dto;

public record DashboardStatsResponse(
        long totalEvents,
        long pendingEvents,
        long processingEvents,
        long retryingEvents,
        long deliveredEvents,
        long deadLetterEvents,
        long totalAttempts,
        long successfulAttempts,
        long failedAttempts
) {
}
