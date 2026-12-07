package com.hookguard.security;

import com.hookguard.exception.InvalidDestinationUrlException;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DestinationUrlValidatorTest {

    @Test
    void acceptsPublicHttpAndHttpsUrls() {
        DestinationUrlValidator validator = new DestinationUrlValidator(
                false,
                host -> new InetAddress[]{InetAddress.getByAddress(host, new byte[]{93, (byte) 184, (byte) 216, 34})}
        );

        URI httpsUri = validator.validate("https://example.com/webhooks/orders");
        URI httpUri = validator.validate("HTTP://example.com:8080/hooks");

        assertThat(httpsUri.getHost()).isEqualTo("example.com");
        assertThat(httpUri.getScheme()).isEqualToIgnoringCase("http");
    }

    @Test
    void rejectsBlankMalformedMissingHostCredentialsAndUnsupportedSchemes() {
        DestinationUrlValidator validator = new DestinationUrlValidator(
                false,
                host -> new InetAddress[]{InetAddress.getByAddress(host, new byte[]{93, (byte) 184, (byte) 216, 34})}
        );

        assertThatThrownBy(() -> validator.validate(null)).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validate("   ")).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validate("not a valid uri")).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validate("https:///missing-host")).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validate("ftp://example.com/file")).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validate("file:///etc/passwd")).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validate("https://user:pass@example.com/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class);
    }

    @Test
    void blocksLoopbackPrivateLinkLocalAndUnsafeIpsByDefault() {
        DestinationUrlValidator strictValidator = new DestinationUrlValidator(false);

        assertThatThrownBy(() -> strictValidator.validate("http://127.0.0.1:8080/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> strictValidator.validate("http://localhost:8080/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> strictValidator.validate("http://[::1]:8080/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> strictValidator.validate("http://10.0.0.5/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> strictValidator.validate("http://172.16.0.1/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> strictValidator.validate("http://192.168.1.10/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> strictValidator.validate("http://169.254.169.254/latest/meta-data/"))
                .isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> strictValidator.validate("http://100.64.0.1/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> strictValidator.validate("http://[fc00::1]/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> strictValidator.validate("http://0.0.0.0:8080/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class);
    }

    @Test
    void rejectsUnresolvableHostsWhenPrivateTargetsBlocked() {
        DestinationUrlValidator strictValidator = new DestinationUrlValidator(
                false,
                host -> {
                    throw new UnknownHostException(host);
                }
        );

        assertThatThrownBy(() -> strictValidator.validate("https://nonexistent.invalid/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class);
    }

    @Test
    void allowsPrivateTargetsOnlyWhenConfiguredForLocalDevAndTests() {
        DestinationUrlValidator localValidator = new DestinationUrlValidator(true);

        URI uri = localValidator.validate("http://127.0.0.1:8080/hook");
        assertThat(uri.getHost()).isEqualTo("127.0.0.1");

        // Still rejects unsupported schemes even when private targets are allowed
        assertThatThrownBy(() -> localValidator.validate("file:///tmp/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class);
    }

    @Test
    void validateForRegistrationAcceptsValidHttpAndHttpsWithoutDnsLookup() {
        AtomicBoolean dnsCalled = new AtomicBoolean(false);
        DestinationUrlValidator validator = new DestinationUrlValidator(
                false,
                host -> {
                    dnsCalled.set(true);
                    throw new UnknownHostException(host);
                }
        );

        URI httpsUri = validator.validateForRegistration("https://example.com:8443/webhooks/orders");
        URI httpUri = validator.validateForRegistration("HTTP://example.com:8080/hooks");

        assertThat(httpsUri.getHost()).isEqualTo("example.com");
        assertThat(httpsUri.getPort()).isEqualTo(8443);
        assertThat(httpUri.getScheme()).isEqualToIgnoringCase("http");
        assertThat(dnsCalled).isFalse();
    }

    @Test
    void validateForRegistrationRejectsUnsupportedMalformedMissingHostCredentialsInvalidPortsAndControlChars() {
        DestinationUrlValidator validator = new DestinationUrlValidator(false);

        assertThatThrownBy(() -> validator.validateForRegistration(null)).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validateForRegistration("   ")).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validateForRegistration("ftp://example.com/hook")).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validateForRegistration("javascript:alert(1)")).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validateForRegistration("not a valid url")).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validateForRegistration("https:///missing-host")).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validateForRegistration("https://user:pass@example.com/hook")).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validateForRegistration("https://example.com:0/hook")).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validateForRegistration("https://example.com:70000/hook")).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validateForRegistration("https://example.com:/hook")).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validateForRegistration("https://example.com:abc/hook")).isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validateForRegistration("https://example.com/hook\nX-Injected: true"))
                .isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> validator.validateForRegistration("https://example.com/hook\r"))
                .isInstanceOf(InvalidDestinationUrlException.class);
    }

    @Test
    void validateForRegistrationBlocksLiteralUnsafeIpsWithoutExposingInternalDetails() {
        DestinationUrlValidator validator = new DestinationUrlValidator(
                false,
                host -> {
                    throw new AssertionError("DNS lookup must not happen during registration");
                }
        );

        String[] unsafeUrls = {
                "http://127.0.0.1:8080/hook",
                "http://[::1]:8080/hook",
                "http://10.0.0.5/hook",
                "http://172.16.0.1/hook",
                "http://192.168.1.10/hook",
                "http://169.254.169.254/latest/meta-data/",
                "http://[fe80::1]/hook",
                "http://[fc00::1]/hook",
                "http://100.64.0.1/hook",
                "http://0.0.0.0:8080/hook"
        };

        for (String url : unsafeUrls) {
            assertThatThrownBy(() -> validator.validateForRegistration(url))
                    .isInstanceOf(InvalidDestinationUrlException.class)
                    .hasMessage("Destination URL target address is not allowed");
        }
    }

    @Test
    void validateForRegistrationRespectsAllowPrivateTargetsWhileKeepingStructuralChecks() {
        DestinationUrlValidator localValidator = new DestinationUrlValidator(true);

        URI loopback = localValidator.validateForRegistration("http://127.0.0.1:8080/hook");
        URI privateNet = localValidator.validateForRegistration("http://10.0.0.5/hook");
        assertThat(loopback.getHost()).isEqualTo("127.0.0.1");
        assertThat(privateNet.getHost()).isEqualTo("10.0.0.5");

        assertThatThrownBy(() -> localValidator.validateForRegistration("ftp://127.0.0.1/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> localValidator.validateForRegistration("http://user:pass@127.0.0.1/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class);
        assertThatThrownBy(() -> localValidator.validateForRegistration("http://127.0.0.1:70000/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class);
    }

    @Test
    void deliveryTimeValidationStillPerformsDnsSsrfCheckAfterRegistrationValidationPasses() {
        DestinationUrlValidator validator = new DestinationUrlValidator(
                false,
                host -> new InetAddress[]{InetAddress.getByAddress(host, new byte[]{127, 0, 0, 1})}
        );

        URI registered = validator.validateForRegistration("https://rebind.example.com/hook");
        assertThat(registered.getHost()).isEqualTo("rebind.example.com");

        assertThatThrownBy(() -> validator.validate("https://rebind.example.com/hook"))
                .isInstanceOf(InvalidDestinationUrlException.class)
                .hasMessage("Destination URL target address is not allowed");
    }
}
