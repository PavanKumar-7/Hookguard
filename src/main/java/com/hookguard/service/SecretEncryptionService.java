package com.hookguard.service;

import com.hookguard.config.SecretEncryptionProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Envelope AES-256-GCM encryption for webhook signing secrets with versioned key support.
 * Ciphertext format: enc:<keyVersion>:<base64Nonce12>:<base64CiphertextAndTag>
 */
@Service
public class SecretEncryptionService {

    private static final String ENCRYPTED_PREFIX = "enc:";
    private static final String CIPHER_ALGORITHM = "AES/GCM/NoPadding";
    private static final String KEY_ALGORITHM = "AES";
    private static final int AES_256_KEY_BYTES = 32;
    private static final int GCM_NONCE_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;

    private final SecureRandom secureRandom = new SecureRandom();
    private final String currentKeyVersion;
    private final SecretKey currentKey;
    private final Map<String, SecretKey> decryptionKeys;
    private final boolean allowLegacyPlaintextRead;

    @Autowired
    public SecretEncryptionService(SecretEncryptionProperties properties) {
        if (properties == null) {
            throw new IllegalStateException("Secret encryption properties must be configured");
        }
        String version = properties.getKeyVersion() == null ? "" : properties.getKeyVersion().trim();
        if (version.isEmpty() || version.contains(":")) {
            throw new IllegalStateException("Secret encryption key version must be non-blank and must not contain ':'");
        }
        this.currentKeyVersion = version;
        this.currentKey = decodeAes256Key(properties.getMasterKey(), "current master key (" + version + ")");

        Map<String, SecretKey> keyRing = new HashMap<>();
        keyRing.put(version, this.currentKey);
        parsePreviousKeys(properties.getPreviousKeys(), keyRing);

        this.decryptionKeys = Collections.unmodifiableMap(keyRing);
        this.allowLegacyPlaintextRead = properties.isAllowLegacyPlaintextRead();
    }

    /**
     * Ephemeral legacy-plaintext-compatible encryption service for backward-compatible unit-test constructors.
     */
    static SecretEncryptionService createLegacyPlaintextFallbackForUnitTests() {
        byte[] ephemeralKey = new byte[AES_256_KEY_BYTES];
        new SecureRandom().nextBytes(ephemeralKey);
        SecretEncryptionProperties properties = new SecretEncryptionProperties();
        properties.setMasterKey(Base64.getEncoder().encodeToString(ephemeralKey));
        properties.setAllowLegacyPlaintextRead(true);
        return new SecretEncryptionService(properties);
    }

    public boolean isEncrypted(String storedValue) {
        return storedValue != null && storedValue.startsWith(ENCRYPTED_PREFIX);
    }

    public String encrypt(String plaintextSecret, Long organizationId) {
        if (plaintextSecret == null || plaintextSecret.isBlank()) {
            throw new IllegalArgumentException("Signing secret must not be blank");
        }
        if (organizationId == null || organizationId <= 0) {
            throw new IllegalArgumentException("Organization ID must be positive for secret encryption");
        }

        byte[] nonce = new byte[GCM_NONCE_BYTES];
        secureRandom.nextBytes(nonce);

        byte[] aad = buildAad(currentKeyVersion, organizationId);
        byte[] plaintextBytes = plaintextSecret.getBytes(StandardCharsets.UTF_8);

        try {
            Cipher cipher = Cipher.getInstance(CIPHER_ALGORITHM);
            cipher.init(Cipher.ENCRYPT_MODE, currentKey, new GCMParameterSpec(GCM_TAG_BITS, nonce));
            cipher.updateAAD(aad);
            byte[] ciphertext = cipher.doFinal(plaintextBytes);
            return ENCRYPTED_PREFIX
                    + currentKeyVersion
                    + ":"
                    + Base64.getEncoder().encodeToString(nonce)
                    + ":"
                    + Base64.getEncoder().encodeToString(ciphertext);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to encrypt webhook signing secret", ex);
        }
    }

    public String decrypt(String storedValue, Long organizationId) {
        if (storedValue == null || storedValue.isBlank()) {
            throw new IllegalStateException("Stored signing secret is empty");
        }
        if (!isEncrypted(storedValue)) {
            if (allowLegacyPlaintextRead) {
                return storedValue;
            }
            throw new IllegalStateException("Legacy plaintext signing secrets are disallowed");
        }
        if (organizationId == null || organizationId <= 0) {
            throw new IllegalArgumentException("Organization ID must be positive for secret decryption");
        }

        String[] parts = storedValue.split(":", 4);
        if (parts.length != 4 || !"enc".equals(parts[0])) {
            throw new IllegalStateException("Malformed encrypted signing secret envelope");
        }

        String keyVersion = parts[1];
        SecretKey key = decryptionKeys.get(keyVersion);
        if (key == null) {
            throw new IllegalStateException("No decryption key configured for signing secret key version: " + keyVersion);
        }

        byte[] nonce;
        byte[] ciphertext;
        try {
            nonce = Base64.getDecoder().decode(parts[2]);
            ciphertext = Base64.getDecoder().decode(parts[3]);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("Malformed Base64 encoding in encrypted signing secret", ex);
        }

        if (nonce.length != GCM_NONCE_BYTES || ciphertext.length < (GCM_TAG_BITS / 8)) {
            throw new IllegalStateException("Invalid nonce or ciphertext length in encrypted signing secret");
        }

        byte[] aad = buildAad(keyVersion, organizationId);
        try {
            Cipher cipher = Cipher.getInstance(CIPHER_ALGORITHM);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, nonce));
            cipher.updateAAD(aad);
            byte[] plaintext = cipher.doFinal(ciphertext);
            return new String(plaintext, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to decrypt or authenticate webhook signing secret", ex);
        }
    }

    private byte[] buildAad(String keyVersion, Long organizationId) {
        return ("hookguard:signing_secret:" + keyVersion + ":" + organizationId).getBytes(StandardCharsets.UTF_8);
    }

    private void parsePreviousKeys(String previousKeysRaw, Map<String, SecretKey> keyRing) {
        if (previousKeysRaw == null || previousKeysRaw.isBlank()) {
            return;
        }
        String[] entries = previousKeysRaw.split(",");
        for (String rawEntry : entries) {
            String trimmed = rawEntry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int sep = trimmed.indexOf(':');
            if (sep <= 0 || sep == trimmed.length() - 1) {
                throw new IllegalStateException("Invalid previous secret encryption key entry format; expected version:base64Key");
            }
            String version = trimmed.substring(0, sep).trim();
            String base64Key = trimmed.substring(sep + 1).trim();
            if (keyRing.containsKey(version)) {
                throw new IllegalStateException("Duplicate secret encryption key version configured: " + version);
            }
            keyRing.put(version, decodeAes256Key(base64Key, "previous key (" + version + ")"));
        }
    }

    private SecretKey decodeAes256Key(String base64Key, String label) {
        if (base64Key == null || base64Key.isBlank()) {
            throw new IllegalStateException("Missing Base64 AES-256 secret encryption key for " + label);
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(base64Key.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("Invalid Base64 secret encryption key for " + label, ex);
        }
        if (decoded.length != AES_256_KEY_BYTES) {
            throw new IllegalStateException(
                    "Invalid AES-256 key length for " + label + ": expected 32 bytes, got " + decoded.length
            );
        }
        return new SecretKeySpec(decoded, KEY_ALGORITHM);
    }
}
