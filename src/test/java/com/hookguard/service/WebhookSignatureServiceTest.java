package com.hookguard.service;

import com.hookguard.exception.InvalidWebhookSignatureException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookSignatureServiceTest {

    private WebhookSignatureService signatureService;

    @BeforeEach
    void setUp() {
        signatureService = new WebhookSignatureService();
    }

    @Test
    void generateSecretProducesPrefixed64HexCharacters() {
        String first = signatureService.generateSecret();
        String second = signatureService.generateSecret();

        assertThat(first).startsWith("whsec_");
        assertThat(first).hasSize(70);
        assertThat(first.substring(6)).matches("^[0-9a-f]{64}$");
        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void verifySignatureAcceptsValidLowercaseAndUppercaseHexSignatures() {
        String secret = "whsec_0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        byte[] payload = "{\"event\":\"order.created\"}".getBytes(StandardCharsets.UTF_8);

        String lowercaseSignature = signatureService.computeSignatureHeader(payload, secret);
        String uppercaseSignature = "sha256=" + lowercaseSignature.substring(7).toUpperCase(Locale.ROOT);

        assertThatCode(() -> signatureService.verifySignature(payload, secret, lowercaseSignature))
                .doesNotThrowAnyException();
        assertThatCode(() -> signatureService.verifySignature(payload, secret, uppercaseSignature))
                .doesNotThrowAnyException();
    }

    @Test
    void verifySignatureRejectsModifiedBodyAndWrongSecret() {
        String secret = "whsec_secret_one";
        String otherSecret = "whsec_secret_two";
        byte[] originalPayload = "{\"amount\":100}".getBytes(StandardCharsets.UTF_8);
        byte[] modifiedPayload = "{\"amount\": 100}".getBytes(StandardCharsets.UTF_8);

        String signature = signatureService.computeSignatureHeader(originalPayload, secret);

        assertThatThrownBy(() -> signatureService.verifySignature(modifiedPayload, secret, signature))
                .isInstanceOf(InvalidWebhookSignatureException.class);
        assertThatThrownBy(() -> signatureService.verifySignature(originalPayload, otherSecret, signature))
                .isInstanceOf(InvalidWebhookSignatureException.class);
    }

    @Test
    void verifySignatureRejectsMissingAndMalformedHeaders() {
        String secret = "whsec_secret_one";
        byte[] payload = "{\"amount\":100}".getBytes(StandardCharsets.UTF_8);
        String validSignature = signatureService.computeSignatureHeader(payload, secret);

        assertThatThrownBy(() -> signatureService.verifySignature(payload, secret, null))
                .isInstanceOf(InvalidWebhookSignatureException.class);
        assertThatThrownBy(() -> signatureService.verifySignature(payload, secret, "   "))
                .isInstanceOf(InvalidWebhookSignatureException.class);
        assertThatThrownBy(() -> signatureService.verifySignature(payload, secret, validSignature.substring(7)))
                .isInstanceOf(InvalidWebhookSignatureException.class);
        assertThatThrownBy(() -> signatureService.verifySignature(payload, secret, "SHA256=" + validSignature.substring(7)))
                .isInstanceOf(InvalidWebhookSignatureException.class);
        assertThatThrownBy(() -> signatureService.verifySignature(payload, secret, "sha256=abcd"))
                .isInstanceOf(InvalidWebhookSignatureException.class);
        assertThatThrownBy(() -> signatureService.verifySignature(
                payload,
                secret,
                "sha256=" + "z".repeat(64)
        )).isInstanceOf(InvalidWebhookSignatureException.class);
    }
}
