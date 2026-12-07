package com.hookguard.service;

import com.hookguard.exception.InvalidWebhookSignatureException;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;

@Service
public class WebhookSignatureService {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final String SIGNATURE_PREFIX = "sha256=";
    private static final String SECRET_PREFIX = "whsec_";
    private static final int SECRET_BYTE_LENGTH = 32;
    private static final int SHA256_BYTE_LENGTH = 32;
    private static final int SHA256_HEX_LENGTH = SHA256_BYTE_LENGTH * 2;

    private final SecureRandom secureRandom = new SecureRandom();
    private final HexFormat hexFormat = HexFormat.of();

    public String generateSecret() {
        byte[] randomBytes = new byte[SECRET_BYTE_LENGTH];
        secureRandom.nextBytes(randomBytes);
        return SECRET_PREFIX + hexFormat.formatHex(randomBytes);
    }

    public String computeSignatureHeader(byte[] payload, String secret) {
        byte[] macBytes = calculateHmacSha256(payload, secret);
        return SIGNATURE_PREFIX + hexFormat.formatHex(macBytes);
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
        if (signatureHeader == null || signatureHeader.isBlank() || !signatureHeader.startsWith(SIGNATURE_PREFIX)) {
            throw new InvalidWebhookSignatureException();
        }

        String hexPart = signatureHeader.substring(SIGNATURE_PREFIX.length());
        if (hexPart.length() != SHA256_HEX_LENGTH) {
            throw new InvalidWebhookSignatureException();
        }

        byte[] providedBytes;
        try {
            providedBytes = hexFormat.parseHex(hexPart);
        } catch (IllegalArgumentException ex) {
            throw new InvalidWebhookSignatureException();
        }

        byte[] expectedBytes = calculateHmacSha256(payload, secret);
        if (!MessageDigest.isEqual(expectedBytes, providedBytes)) {
            throw new InvalidWebhookSignatureException();
        }
    }
}
