package com.hookguard.service;

import com.hookguard.exception.InvalidWebhookSignatureException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;

/**
 * Computes and verifies webhook HMAC-SHA256 signatures.
 *
 * <p>Supports versioned replay-protected signatures ({@code t=<epochSeconds>,v1=<hex>}) binding
 * timestamp, eventId, eventType, and exact raw payload bytes using length-prefixed canonical encoding,
 * as well as legacy payload-only signatures ({@code sha256=<hex>}) when enabled for migration.
 */
@Service
public class WebhookSignatureService {

    public static final long DEFAULT_REPLAY_WINDOW_SECONDS = 300L;
    public static final long DEFAULT_MAX_FUTURE_SKEW_SECONDS = 60L;

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final String LEGACY_SIGNATURE_PREFIX = "sha256=";
    private static final String VERSIONED_TIMESTAMP_PREFIX = "t=";
    private static final String VERSIONED_SIG_MARKER = ",v1=";
    private static final String SECRET_PREFIX = "whsec_";
    private static final int SECRET_BYTE_LENGTH = 32;
    private static final int SHA256_BYTE_LENGTH = 32;
    private static final int SHA256_HEX_LENGTH = SHA256_BYTE_LENGTH * 2;

    private final SecureRandom secureRandom = new SecureRandom();
    private final HexFormat hexFormat = HexFormat.of();
    private final long replayWindowSeconds;
    private final long maxFutureSkewSeconds;
    private final boolean allowLegacyV0;
    private final Clock clock;

    public WebhookSignatureService() {
        this(DEFAULT_REPLAY_WINDOW_SECONDS, DEFAULT_MAX_FUTURE_SKEW_SECONDS, true, Clock.systemUTC());
    }

    @Autowired
    public WebhookSignatureService(
            @Value("${hookguard.webhook.signature.replay-window-seconds:" + DEFAULT_REPLAY_WINDOW_SECONDS + "}")
            long replayWindowSeconds,
            @Value("${hookguard.webhook.signature.max-future-skew-seconds:" + DEFAULT_MAX_FUTURE_SKEW_SECONDS + "}")
            long maxFutureSkewSeconds,
            @Value("${hookguard.webhook.signature.allow-legacy-v0:true}")
            boolean allowLegacyV0
    ) {
        this(replayWindowSeconds, maxFutureSkewSeconds, allowLegacyV0, Clock.systemUTC());
    }

    public WebhookSignatureService(
            long replayWindowSeconds,
            long maxFutureSkewSeconds,
            boolean allowLegacyV0,
            Clock clock
    ) {
        if (replayWindowSeconds <= 0) {
            throw new IllegalArgumentException("Replay window seconds must be positive");
        }
        if (maxFutureSkewSeconds < 0) {
            throw new IllegalArgumentException("Max future skew seconds must be non-negative");
        }
        this.replayWindowSeconds = replayWindowSeconds;
        this.maxFutureSkewSeconds = maxFutureSkewSeconds;
        this.allowLegacyV0 = allowLegacyV0;
        this.clock = clock;
    }

    public String generateSecret() {
        byte[] randomBytes = new byte[SECRET_BYTE_LENGTH];
        secureRandom.nextBytes(randomBytes);
        return SECRET_PREFIX + hexFormat.formatHex(randomBytes);
    }

    public String computeSignatureHeader(byte[] payload, String secret) {
        byte[] macBytes = calculateHmacSha256(payload, secret);
        return LEGACY_SIGNATURE_PREFIX + hexFormat.formatHex(macBytes);
    }

    public String computeV1SignatureHeader(byte[] payload, String secret, String eventId, String eventType) {
        long timestampEpochSeconds = Instant.now(clock).getEpochSecond();
        return computeV1SignatureHeader(payload, secret, eventId, eventType, timestampEpochSeconds);
    }

    public String computeV1SignatureHeader(
            byte[] payload,
            String secret,
            String eventId,
            String eventType,
            long timestampEpochSeconds
    ) {
        byte[] canonicalBytes = buildCanonicalV1Payload(timestampEpochSeconds, eventId, eventType, payload);
        byte[] macBytes = calculateHmacSha256(canonicalBytes, secret);
        return VERSIONED_TIMESTAMP_PREFIX + timestampEpochSeconds + VERSIONED_SIG_MARKER + hexFormat.formatHex(macBytes);
    }

    public byte[] calculateHmacSha256(byte[] payload, String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("Signing secret must not be blank");
        }
        byte[] safePayload = payload != null ? payload : new byte[0];
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            SecretKeySpec keySpec = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
            mac.init(keySpec);
            return mac.doFinal(safePayload);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 signature", ex);
        }
    }

    public void verifySignature(byte[] payload, String secret, String signatureHeader) {
        verifySignature(payload, secret, signatureHeader, null, null);
    }

    public void verifySignature(
            byte[] payload,
            String secret,
            String signatureHeader,
            String eventId,
            String eventType
    ) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new InvalidWebhookSignatureException();
        }

        if (signatureHeader.startsWith(VERSIONED_TIMESTAMP_PREFIX)) {
            verifyV1Signature(payload, secret, signatureHeader, eventId, eventType);
            return;
        }

        if (signatureHeader.startsWith(LEGACY_SIGNATURE_PREFIX)) {
            if (!allowLegacyV0) {
                throw new InvalidWebhookSignatureException();
            }
            verifyLegacySignature(payload, secret, signatureHeader);
            return;
        }

        throw new InvalidWebhookSignatureException();
    }

    private void verifyV1Signature(
            byte[] payload,
            String secret,
            String signatureHeader,
            String eventId,
            String eventType
    ) {
        if (eventId == null || eventId.isBlank() || eventType == null || eventType.isBlank()) {
            throw new InvalidWebhookSignatureException();
        }

        int markerIdx = signatureHeader.indexOf(VERSIONED_SIG_MARKER);
        if (markerIdx <= VERSIONED_TIMESTAMP_PREFIX.length()) {
            throw new InvalidWebhookSignatureException();
        }

        String timestampPart = signatureHeader.substring(VERSIONED_TIMESTAMP_PREFIX.length(), markerIdx);
        long timestamp = parseStrictNonNegativeEpochSeconds(timestampPart);
        validateTimestampFreshness(timestamp);

        String hexPart = signatureHeader.substring(markerIdx + VERSIONED_SIG_MARKER.length());
        byte[] providedBytes = parseSha256Hex(hexPart);

        byte[] canonicalBytes = buildCanonicalV1Payload(timestamp, eventId, eventType, payload);
        byte[] expectedBytes = calculateHmacSha256(canonicalBytes, secret);
        if (!MessageDigest.isEqual(expectedBytes, providedBytes)) {
            throw new InvalidWebhookSignatureException();
        }
    }

    private void verifyLegacySignature(byte[] payload, String secret, String signatureHeader) {
        String hexPart = signatureHeader.substring(LEGACY_SIGNATURE_PREFIX.length());
        byte[] providedBytes = parseSha256Hex(hexPart);
        byte[] expectedBytes = calculateHmacSha256(payload, secret);
        if (!MessageDigest.isEqual(expectedBytes, providedBytes)) {
            throw new InvalidWebhookSignatureException();
        }
    }

    private byte[] parseSha256Hex(String hexPart) {
        if (hexPart.length() != SHA256_HEX_LENGTH) {
            throw new InvalidWebhookSignatureException();
        }
        try {
            return hexFormat.parseHex(hexPart);
        } catch (IllegalArgumentException ex) {
            throw new InvalidWebhookSignatureException();
        }
    }

    private long parseStrictNonNegativeEpochSeconds(String value) {
        if (value.isEmpty() || value.length() > 19) {
            throw new InvalidWebhookSignatureException();
        }
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch < '0' || ch > '9') {
                throw new InvalidWebhookSignatureException();
            }
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            throw new InvalidWebhookSignatureException();
        }
    }

    private void validateTimestampFreshness(long timestampEpochSeconds) {
        long nowEpochSeconds = Instant.now(clock).getEpochSecond();
        if (timestampEpochSeconds < (nowEpochSeconds - replayWindowSeconds)) {
            throw new InvalidWebhookSignatureException();
        }
        if (timestampEpochSeconds > (nowEpochSeconds + maxFutureSkewSeconds)) {
            throw new InvalidWebhookSignatureException();
        }
    }

    /**
     * Length-prefixed canonical representation prevents field boundary collisions:
     * {@code "v1\n<timestamp>\n<eventIdUtf8Len>:<eventId>\n<eventTypeUtf8Len>:<eventType>\n" || rawPayload}
     */
    byte[] buildCanonicalV1Payload(long timestampEpochSeconds, String eventId, String eventType, byte[] rawPayload) {
        byte[] eventIdBytes = eventId.getBytes(StandardCharsets.UTF_8);
        byte[] eventTypeBytes = eventType.getBytes(StandardCharsets.UTF_8);
        byte[] safePayload = rawPayload != null ? rawPayload : new byte[0];

        String prefix = "v1\n" + timestampEpochSeconds + "\n" + eventIdBytes.length + ":";
        byte[] prefixBytes = prefix.getBytes(StandardCharsets.UTF_8);
        byte[] midBytes = ("\n" + eventTypeBytes.length + ":").getBytes(StandardCharsets.UTF_8);

        ByteArrayOutputStream out = new ByteArrayOutputStream(
                prefixBytes.length + eventIdBytes.length + midBytes.length + eventTypeBytes.length + 1 + safePayload.length
        );
        out.writeBytes(prefixBytes);
        out.writeBytes(eventIdBytes);
        out.writeBytes(midBytes);
        out.writeBytes(eventTypeBytes);
        out.write('\n');
        out.writeBytes(safePayload);
        return out.toByteArray();
    }
}
