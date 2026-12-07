package com.hookguard.security;

import com.hookguard.config.RateLimitProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounded in-memory rate limiter for single-instance deployment protection.
 * Distributed deployments require a shared external store (e.g., Redis) plus edge rate limiting.
 */
@Service
public class InMemoryRateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(InMemoryRateLimiterService.class);

    public record RateLimitDecision(boolean allowed, long retryAfterSeconds) {
        public static RateLimitDecision allow() {
            return new RateLimitDecision(true, 0L);
        }

        public static RateLimitDecision reject(long retryAfterSeconds) {
            return new RateLimitDecision(false, Math.max(1L, retryAfterSeconds));
        }
    }

    private static final class FixedWindowCounter {
        long windowStartEpochSec;
        long windowSeconds;
        int count;

        FixedWindowCounter(long windowStartEpochSec, long windowSeconds, int count) {
            this.windowStartEpochSec = windowStartEpochSec;
            this.windowSeconds = windowSeconds;
            this.count = count;
        }
    }

    private static final class FailureTracker {
        long windowStartEpochSec;
        int failureCount;
        long blockedUntilEpochSec;

        FailureTracker(long windowStartEpochSec) {
            this.windowStartEpochSec = windowStartEpochSec;
        }
    }

    private final RateLimitProperties properties;
    private final Clock clock;
    private final int maxTrackedKeys;
    private final Map<String, FixedWindowCounter> requestCounters;
    private final Map<String, FailureTracker> loginFailureTrackers;

    @Autowired
    public InMemoryRateLimiterService(RateLimitProperties properties) {
        this(properties, Clock.systemUTC());
    }

    public InMemoryRateLimiterService(RateLimitProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
        this.maxTrackedKeys = Math.max(100, properties.getMaxTrackedKeys());
        this.requestCounters = createBoundedLruMap(this.maxTrackedKeys);
        this.loginFailureTrackers = createBoundedLruMap(this.maxTrackedKeys);
    }

    private <V> Map<String, V> createBoundedLruMap(int maxEntries) {
        return Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, V> eldest) {
                return size() > maxEntries;
            }
        });
    }

    public RateLimitDecision checkRequest(String bucket, String key, RateLimitProperties.WindowRule rule) {
        if (!properties.isEnabled() || rule == null || rule.getMaxRequests() <= 0 || rule.getWindowSeconds() <= 0) {
            return RateLimitDecision.allow();
        }
        try {
            long nowSec = Instant.now(clock).getEpochSecond();
            String compositeKey = bucket + ":" + normalizeKey(key);
            long windowSec = rule.getWindowSeconds();

            synchronized (requestCounters) {
                FixedWindowCounter counter = requestCounters.get(compositeKey);
                if (counter == null || (nowSec - counter.windowStartEpochSec) >= windowSec) {
                    if (counter == null && requestCounters.size() >= maxTrackedKeys) {
                        purgeExpiredCounters(nowSec);
                    }
                    requestCounters.put(compositeKey, new FixedWindowCounter(nowSec, windowSec, 1));
                    return RateLimitDecision.allow();
                }

                if (counter.count >= rule.getMaxRequests()) {
                    long retryAfter = Math.max(1L, windowSec - (nowSec - counter.windowStartEpochSec));
                    return RateLimitDecision.reject(retryAfter);
                }

                counter.count++;
                return RateLimitDecision.allow();
            }
        } catch (RuntimeException ex) {
            // Fail-open on storage unavailability rather than locking out all legitimate traffic.
            log.warn("Rate limiter storage unavailable for bucket={}; allowing request", bucket, ex);
            return RateLimitDecision.allow();
        }
    }

    public RateLimitDecision checkLoginAllowed(String clientIp, String normalizedEmail) {
        if (!properties.isEnabled()) {
            return RateLimitDecision.allow();
        }
        RateLimitProperties.LoginFailureRule rule = properties.getLoginFailure();
        if (rule == null || rule.getFreeAttempts() <= 0) {
            return RateLimitDecision.allow();
        }
        try {
            long nowSec = Instant.now(clock).getEpochSecond();
            long maxBlocked = 0L;

            synchronized (loginFailureTrackers) {
                maxBlocked = Math.max(maxBlocked, remainingBlockSeconds(pairKey(clientIp, normalizedEmail), nowSec, rule));
                maxBlocked = Math.max(maxBlocked, remainingBlockSeconds(emailKey(normalizedEmail), nowSec, rule));
            }

            return maxBlocked > 0 ? RateLimitDecision.reject(maxBlocked) : RateLimitDecision.allow();
        } catch (RuntimeException ex) {
            log.warn("Login failure tracker unavailable; allowing login attempt", ex);
            return RateLimitDecision.allow();
        }
    }

    public void recordLoginFailure(String clientIp, String normalizedEmail) {
        if (!properties.isEnabled()) {
            return;
        }
        RateLimitProperties.LoginFailureRule rule = properties.getLoginFailure();
        if (rule == null || rule.getFreeAttempts() <= 0) {
            return;
        }
        try {
            long nowSec = Instant.now(clock).getEpochSecond();
            synchronized (loginFailureTrackers) {
                incrementFailure(pairKey(clientIp, normalizedEmail), nowSec, rule, 1);
                // Account-wide distributed failure protection uses 2x freeAttempts so distributed guesses
                // trigger temporary cooldowns while avoiding easy single-IP lockout DoS of a victim.
                incrementFailure(emailKey(normalizedEmail), nowSec, rule, 2);
            }
        } catch (RuntimeException ex) {
            log.warn("Failed to record login failure in rate limiter", ex);
        }
    }

    public void clearLoginFailures(String clientIp, String normalizedEmail) {
        if (!properties.isEnabled()) {
            return;
        }
        try {
            synchronized (loginFailureTrackers) {
                loginFailureTrackers.remove(pairKey(clientIp, normalizedEmail));
                loginFailureTrackers.remove(emailKey(normalizedEmail));
            }
        } catch (RuntimeException ex) {
            log.warn("Failed to clear login failures in rate limiter", ex);
        }
    }

    private long remainingBlockSeconds(String key, long nowSec, RateLimitProperties.LoginFailureRule rule) {
        FailureTracker tracker = loginFailureTrackers.get(key);
        if (tracker == null) {
            return 0L;
        }
        if ((nowSec - tracker.windowStartEpochSec) >= rule.getWindowSeconds() && nowSec >= tracker.blockedUntilEpochSec) {
            loginFailureTrackers.remove(key);
            return 0L;
        }
        if (tracker.blockedUntilEpochSec > nowSec) {
            return tracker.blockedUntilEpochSec - nowSec;
        }
        return 0L;
    }

    private void incrementFailure(
            String key,
            long nowSec,
            RateLimitProperties.LoginFailureRule rule,
            int thresholdMultiplier
    ) {
        FailureTracker tracker = loginFailureTrackers.get(key);
        if (tracker == null || (nowSec - tracker.windowStartEpochSec) >= rule.getWindowSeconds()) {
            if (tracker == null && loginFailureTrackers.size() >= maxTrackedKeys) {
                evictExpiredOrUnblockedFailureTracker(nowSec, rule);
            }
            tracker = new FailureTracker(nowSec);
            loginFailureTrackers.put(key, tracker);
        }
        tracker.failureCount++;

        int freeThreshold = Math.max(1, rule.getFreeAttempts() * thresholdMultiplier);
        if (tracker.failureCount >= freeThreshold) {
            int exponent = Math.min(20, tracker.failureCount - freeThreshold);
            long base = Math.max(1L, rule.getBaseCooldownSeconds());
            long cap = Math.max(base, rule.getMaxCooldownSeconds());
            long cooldown = base;
            for (int i = 0; i < exponent; i++) {
                if (cooldown > cap / 2L) {
                    cooldown = cap;
                    break;
                }
                cooldown *= 2L;
            }
            cooldown = Math.min(cap, cooldown);
            tracker.blockedUntilEpochSec = Math.max(tracker.blockedUntilEpochSec, nowSec + cooldown);
        }
    }

    private void purgeExpiredCounters(long nowSec) {
        Iterator<Map.Entry<String, FixedWindowCounter>> iterator = requestCounters.entrySet().iterator();
        while (iterator.hasNext()) {
            FixedWindowCounter entry = iterator.next().getValue();
            if ((nowSec - entry.windowStartEpochSec) >= entry.windowSeconds) {
                iterator.remove();
            }
        }
    }

    private void evictExpiredOrUnblockedFailureTracker(long nowSec, RateLimitProperties.LoginFailureRule rule) {
        Iterator<Map.Entry<String, FailureTracker>> iterator = loginFailureTrackers.entrySet().iterator();
        while (iterator.hasNext()) {
            FailureTracker entry = iterator.next().getValue();
            if ((nowSec - entry.windowStartEpochSec) >= rule.getWindowSeconds()
                    && nowSec >= entry.blockedUntilEpochSec) {
                iterator.remove();
            }
        }
        if (loginFailureTrackers.size() < maxTrackedKeys) {
            return;
        }
        // Prefer evicting an unblocked entry so flooding arbitrary keys cannot drop active cooldown blocks.
        Iterator<Map.Entry<String, FailureTracker>> unblockedIt = loginFailureTrackers.entrySet().iterator();
        while (unblockedIt.hasNext()) {
            FailureTracker entry = unblockedIt.next().getValue();
            if (entry.blockedUntilEpochSec <= nowSec) {
                unblockedIt.remove();
                return;
            }
        }
    }

    private String pairKey(String clientIp, String normalizedEmail) {
        return "pair:" + normalizeKey(clientIp) + "|" + normalizeKey(normalizedEmail);
    }

    private String emailKey(String normalizedEmail) {
        return "acct:" + normalizeKey(normalizedEmail);
    }

    private String normalizeKey(String key) {
        if (key == null || key.isBlank()) {
            return "unknown";
        }
        String trimmed = key.trim();
        return trimmed.length() > 200 ? trimmed.substring(0, 200) : trimmed;
    }
}
