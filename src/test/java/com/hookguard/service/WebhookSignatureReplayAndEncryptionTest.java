package com.hookguard.service;

import com.hookguard.config.SecretEncryptionProperties;
import com.hookguard.exception.InvalidWebhookSignatureException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookSignatureReplayAndEncryptionTest {

    private static final String KEY_V1 = Base64.getEncoder()
            .encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII));
    private static final String KEY_V2 = Base64.getEncoder()
            .encodeToString("fedcba9876543210fedcba9876543210".getBytes(StandardCharsets.US_ASCII));

    @Test
    void v1SignatureBindsTimestampEventIdEventTypeAndExactPayload() {
        Instant fixedNow = Instant.parse("2026-12-07T12:00:00Z");
        Clock fixedClock = Clock.fixed(fixedNow, ZoneOffset.UTC);
        WebhookSignatureService service = new WebhookSignatureService(300L, 60L, true, fixedClock);

        String secret = "whsec_0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        byte[] payload = "{\"orderId\":\"ord_1\"}".getBytes(StandardCharsets.UTF_8);
        String eventId = "evt_123";
        String eventType = "order.created";

        String validV1 = service.computeV1SignatureHeader(payload, secret, eventId, eventType, fixedNow.getEpochSecond());

        assertThatCode(() -> service.verifySignature(payload, secret, validV1, eventId, eventType))
                .doesNotThrowAnyException();

        // Altered event ID rejected
        assertThatThrownBy(() -> service.verifySignature(payload, secret, validV1, "evt_999", eventType))
                .isInstanceOf(InvalidWebhookSignatureException.class);

        // Altered event type rejected
        assertThatThrownBy(() -> service.verifySignature(payload, secret, validV1, eventId, "order.deleted"))
                .isInstanceOf(InvalidWebhookSignatureException.class);

        // Length-prefix collision attempt ("a.b" + "c" vs "a" + "b.c") rejected
        String dotHeader = service.computeV1SignatureHeader(payload, secret, "a.b", "c", fixedNow.getEpochSecond());
        assertThatThrownBy(() -> service.verifySignature(payload, secret, dotHeader, "a", "b.c"))
                .isInstanceOf(InvalidWebhookSignatureException.class);

        // Expired timestamp rejected (301s old)
        long expiredTs = fixedNow.minusSeconds(301).getEpochSecond();
        String expiredHeader = service.computeV1SignatureHeader(payload, secret, eventId, eventType, expiredTs);
        assertThatThrownBy(() -> service.verifySignature(payload, secret, expiredHeader, eventId, eventType))
                .isInstanceOf(InvalidWebhookSignatureException.class);

        // Future timestamp beyond clock skew rejected (61s ahead)
        long futureTs = fixedNow.plusSeconds(61).getEpochSecond();
        String futureHeader = service.computeV1SignatureHeader(payload, secret, eventId, eventType, futureTs);
        assertThatThrownBy(() -> service.verifySignature(payload, secret, futureHeader, eventId, eventType))
                .isInstanceOf(InvalidWebhookSignatureException.class);

        // Slight clock skew within tolerance accepted
        long slightFutureTs = fixedNow.plusSeconds(30).getEpochSecond();
        String slightFutureHeader = service.computeV1SignatureHeader(payload, secret, eventId, eventType, slightFutureTs);
        assertThatCode(() -> service.verifySignature(payload, secret, slightFutureHeader, eventId, eventType))
                .doesNotThrowAnyException();

        // Malformed timestamp rejected
        assertThatThrownBy(() -> service.verifySignature(
                payload,
                secret,
                "t=+123,v1=" + "a".repeat(64),
                eventId,
                eventType
        )).isInstanceOf(InvalidWebhookSignatureException.class);
    }

    @Test
    void legacyV0CanBeDisabledAfterMigration() {
        WebhookSignatureService strictService = new WebhookSignatureService(300L, 60L, false, Clock.systemUTC());
        String secret = "whsec_0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        byte[] payload = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        String legacyHeader = strictService.computeSignatureHeader(payload, secret);

        assertThatThrownBy(() -> strictService.verifySignature(payload, secret, legacyHeader, "evt_1", "test.event"))
                .isInstanceOf(InvalidWebhookSignatureException.class);
    }

    @Test
    void aes256GcmEncryptsWithUniqueNoncesAadKeyRotationAndFailsSafely() {
        SecretEncryptionProperties v1Props = new SecretEncryptionProperties();
        v1Props.setKeyVersion("v1");
        v1Props.setMasterKey(KEY_V1);
        SecretEncryptionService v1Service = new SecretEncryptionService(v1Props);

        String plaintext = "whsec_abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789";
        String enc1 = v1Service.encrypt(plaintext, 10L);
        String enc2 = v1Service.encrypt(plaintext, 10L);

        assertThat(enc1).startsWith("enc:v1:");
        assertThat(enc1).isNotEqualTo(enc2);
        assertThat(enc1).doesNotContain(plaintext);
        assertThat(v1Service.decrypt(enc1, 10L)).isEqualTo(plaintext);

        // AAD binds ciphertext to organization ID
        assertThatThrownBy(() -> v1Service.decrypt(enc1, 11L))
                .isInstanceOf(IllegalStateException.class);

        // Planned key rotation: v2 active, v1 retained in previousKeys
        SecretEncryptionProperties v2Props = new SecretEncryptionProperties();
        v2Props.setKeyVersion("v2");
        v2Props.setMasterKey(KEY_V2);
        v2Props.setPreviousKeys("v1:" + KEY_V1);
        SecretEncryptionService v2Service = new SecretEncryptionService(v2Props);

        assertThat(v2Service.decrypt(enc1, 10L)).isEqualTo(plaintext);
        String encV2 = v2Service.encrypt(plaintext, 10L);
        assertThat(encV2).startsWith("enc:v2:");
        assertThat(v2Service.decrypt(encV2, 10L)).isEqualTo(plaintext);

        // Missing/invalid master key fails safely at startup
        SecretEncryptionProperties emptyProps = new SecretEncryptionProperties();
        assertThatThrownBy(() -> new SecretEncryptionService(emptyProps))
                .isInstanceOf(IllegalStateException.class);

        SecretEncryptionProperties badProps = new SecretEncryptionProperties();
        badProps.setMasterKey("not-valid-base64!");
        assertThatThrownBy(() -> new SecretEncryptionService(badProps))
                .isInstanceOf(IllegalStateException.class);

        SecretEncryptionProperties shortProps = new SecretEncryptionProperties();
        shortProps.setMasterKey(Base64.getEncoder().encodeToString(new byte[16]));
        assertThatThrownBy(() -> new SecretEncryptionService(shortProps))
                .isInstanceOf(IllegalStateException.class);

        // Tampered ciphertext/tag fails closed without leaking plaintext
        String[] parts = enc1.split(":", 4);
        byte[] cipherBytes = Base64.getDecoder().decode(parts[3]);
        cipherBytes[0] ^= 0x01;
        String tampered = parts[0] + ":" + parts[1] + ":" + parts[2] + ":" + Base64.getEncoder().encodeToString(cipherBytes);
        assertThatThrownBy(() -> v1Service.decrypt(tampered, 10L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(plaintext);

        // Legacy plaintext reads can be independently disabled
        SecretEncryptionProperties strictProps = new SecretEncryptionProperties();
        strictProps.setKeyVersion("v1");
        strictProps.setMasterKey(KEY_V1);
        strictProps.setAllowLegacyPlaintextRead(false);
        SecretEncryptionService strictService = new SecretEncryptionService(strictProps);
        assertThatThrownBy(() -> strictService.decrypt(plaintext, 10L))
                .isInstanceOf(IllegalStateException.class);
    }
}
