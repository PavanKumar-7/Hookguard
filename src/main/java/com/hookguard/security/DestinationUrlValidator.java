package com.hookguard.security;

import com.hookguard.exception.InvalidDestinationUrlException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * Validates outbound webhook destination URLs against SSRF risks.
 *
 * <p>Note on DNS rebinding: resolving the hostname via {@link InetAddress#getAllByName(String)}
 * before sending an HTTP request prevents direct private-IP and simple internal-DNS SSRF,
 * but because the HTTP client resolves the hostname again when opening the TCP socket,
 * a simple pre-flight lookup cannot completely prevent time-of-check-to-time-of-use (TOCTOU)
 * DNS-rebinding attacks where an attacker switches the DNS record from a public IP to a
 * private IP between validation and socket connection.
 */
@Component
public class DestinationUrlValidator {

    private final boolean allowPrivateTargets;
    private final DnsResolver dnsResolver;

    @Autowired
    public DestinationUrlValidator(
            @Value("${hookguard.delivery.allow-private-targets:false}") boolean allowPrivateTargets
    ) {
        this(allowPrivateTargets, InetAddress::getAllByName);
    }

    DestinationUrlValidator(boolean allowPrivateTargets, DnsResolver dnsResolver) {
        this.allowPrivateTargets = allowPrivateTargets;
        this.dnsResolver = dnsResolver;
    }

    public URI validate(String rawUrl) {
        URI uri = validateStructure(rawUrl);

        if (!allowPrivateTargets) {
            validateResolvedAddresses(uri.getHost());
        }

        return uri;
    }

    public URI validateForRegistration(String rawUrl) {
        URI uri = validateStructure(rawUrl);

        if (!allowPrivateTargets) {
            InetAddress literalAddress = parseIpLiteralWithoutDns(uri.getHost());
            if (literalAddress != null && isUnsafeAddress(literalAddress)) {
                throw new InvalidDestinationUrlException("Destination URL target address is not allowed");
            }
        }

        return uri;
    }

    private URI validateStructure(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new InvalidDestinationUrlException("Destination URL must not be blank");
        }
        if (containsControlCharacters(rawUrl)) {
            throw new InvalidDestinationUrlException("Destination URL must not contain control characters");
        }

        URI uri;
        try {
            uri = new URI(rawUrl.trim());
        } catch (URISyntaxException ex) {
            throw new InvalidDestinationUrlException("Destination URL is malformed");
        }

        String scheme = uri.getScheme();
        if (scheme == null) {
            throw new InvalidDestinationUrlException("Destination URL must use http or https");
        }
        String normalizedScheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(normalizedScheme) && !"https".equals(normalizedScheme)) {
            throw new InvalidDestinationUrlException("Destination URL must use http or https");
        }

        if (uri.getRawUserInfo() != null) {
            throw new InvalidDestinationUrlException("Destination URL must not contain user credentials");
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new InvalidDestinationUrlException("Destination URL must include a valid host");
        }

        int port = uri.getPort();
        String rawAuthority = uri.getRawAuthority();
        if ((rawAuthority != null && rawAuthority.endsWith(":"))
                || (port != -1 && (port < 1 || port > 65535))) {
            throw new InvalidDestinationUrlException("Destination URL has an invalid port");
        }

        return uri;
    }

    private boolean containsControlCharacters(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private InetAddress parseIpLiteralWithoutDns(String host) {
        InetAddress ipv4 = tryParseIpv4Literal(host);
        if (ipv4 != null) {
            return ipv4;
        }
        return tryParseIpv6Literal(host);
    }

    private InetAddress tryParseIpv4Literal(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3) {
                return null;
            }
            int value = 0;
            for (int j = 0; j < part.length(); j++) {
                char c = part.charAt(j);
                if (c < '0' || c > '9') {
                    return null;
                }
                value = value * 10 + (c - '0');
            }
            if (value > 255) {
                return null;
            }
            bytes[i] = (byte) value;
        }
        try {
            return InetAddress.getByAddress(host, bytes);
        } catch (UnknownHostException ex) {
            return null;
        }
    }

    private InetAddress tryParseIpv6Literal(String host) {
        if (!host.startsWith("[") || !host.endsWith("]")) {
            return null;
        }
        String inner = host.substring(1, host.length() - 1);
        int zoneIndex = inner.indexOf('%');
        if (zoneIndex >= 0) {
            inner = inner.substring(0, zoneIndex);
        }
        if (inner.isEmpty() || inner.indexOf(':') < 0) {
            throw new InvalidDestinationUrlException("Destination URL must include a valid host");
        }
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            boolean allowed = (c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'f')
                    || (c >= 'A' && c <= 'F')
                    || c == ':'
                    || c == '.';
            if (!allowed) {
                throw new InvalidDestinationUrlException("Destination URL must include a valid host");
            }
        }
        try {
            return InetAddress.getByName(inner);
        } catch (UnknownHostException ex) {
            throw new InvalidDestinationUrlException("Destination URL must include a valid host");
        }
    }

    private void validateResolvedAddresses(String host) {
        InetAddress[] addresses;
        try {
            addresses = dnsResolver.resolve(host);
        } catch (UnknownHostException ex) {
            throw new InvalidDestinationUrlException("Destination host could not be resolved");
        }

        if (addresses == null || addresses.length == 0) {
            throw new InvalidDestinationUrlException("Destination host could not be resolved");
        }

        for (InetAddress address : addresses) {
            if (isUnsafeAddress(address)) {
                throw new InvalidDestinationUrlException("Destination URL target address is not allowed");
            }
        }
    }

    private boolean isUnsafeAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }

        byte[] raw = address.getAddress();
        if (raw.length == 4) {
            int first = Byte.toUnsignedInt(raw[0]);
            int second = Byte.toUnsignedInt(raw[1]);
            // Carrier-grade NAT 100.64.0.0/10 and "this network" 0.0.0.0/8
            if (first == 0) {
                return true;
            }
            if (first == 100 && second >= 64 && second <= 127) {
                return true;
            }
        } else if (raw.length == 16) {
            int first = Byte.toUnsignedInt(raw[0]);
            // IPv6 Unique Local Address (fc00::/7)
            if ((first & 0xFE) == 0xFC) {
                return true;
            }
        }

        return false;
    }

    @FunctionalInterface
    interface DnsResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }
}
