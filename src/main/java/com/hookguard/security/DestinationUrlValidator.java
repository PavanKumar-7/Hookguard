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
 * Validates outbound webhook destination URLs and resolved IP addresses against SSRF risks.
 *
 * <p>DNS resolution and IP validation are also invoked directly inside the HTTP client's
 * {@code DnsResolver} right before opening the TCP socket, preventing DNS-rebinding TOCTOU
 * between URL validation and socket connection while preserving original hostnames for
 * HTTP {@code Host} headers and TLS SNI/certificate verification.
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

    public DestinationUrlValidator(boolean allowPrivateTargets, DnsResolver dnsResolver) {
        this.allowPrivateTargets = allowPrivateTargets;
        this.dnsResolver = dnsResolver;
    }

    public URI validate(String rawUrl) {
        URI uri = validateStructure(rawUrl);

        if (!allowPrivateTargets) {
            InetAddress literalAddress = parseIpLiteralWithoutDns(uri.getHost());
            if (literalAddress != null && isUnsafeAddress(literalAddress)) {
                throw new InvalidDestinationUrlException("Destination URL target address is not allowed");
            }
            resolveAndValidate(uri.getHost());
        }

        return uri;
    }

    public InetAddress[] resolveAndValidate(String host) {
        if (host == null || host.isBlank()) {
            throw new InvalidDestinationUrlException("Destination URL must include a valid host");
        }

        InetAddress[] addresses;
        try {
            addresses = dnsResolver.resolve(host);
        } catch (UnknownHostException ex) {
            throw new InvalidDestinationUrlException("Destination host could not be resolved");
        }

        if (addresses == null || addresses.length == 0) {
            throw new InvalidDestinationUrlException("Destination host could not be resolved");
        }

        if (!allowPrivateTargets) {
            for (InetAddress address : addresses) {
                if (address == null || isUnsafeAddress(address)) {
                    throw new InvalidDestinationUrlException("Destination URL target address is not allowed");
                }
            }
        }

        return addresses;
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
        String lowerInner = inner.toLowerCase(Locale.ROOT);
        if (!allowPrivateTargets && (lowerInner.startsWith("::ffff:") || lowerInner.matches("^0*:0*:0*:0*:0*:ffff:.*"))) {
            throw new InvalidDestinationUrlException("Destination URL target address is not allowed");
        }
        try {
            return InetAddress.getByName(inner);
        } catch (UnknownHostException ex) {
            throw new InvalidDestinationUrlException("Destination URL must include a valid host");
        }
    }

    boolean isUnsafeAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }

        byte[] raw = address.getAddress();
        if (raw.length == 4) {
            return isUnsafeIpv4(raw);
        } else if (raw.length == 16) {
            return isUnsafeIpv6(raw);
        }

        return true;
    }

    private boolean isUnsafeIpv4(byte[] raw) {
        int b0 = Byte.toUnsignedInt(raw[0]);
        int b1 = Byte.toUnsignedInt(raw[1]);
        int b2 = Byte.toUnsignedInt(raw[2]);

        // 0.0.0.0/8 ("this" network)
        if (b0 == 0) {
            return true;
        }
        // 10.0.0.0/8 (RFC 1918)
        if (b0 == 10) {
            return true;
        }
        // 100.64.0.0/10 (Carrier-Grade NAT, includes 100.100.100.200 metadata)
        if (b0 == 100 && b1 >= 64 && b1 <= 127) {
            return true;
        }
        // 127.0.0.0/8 (Loopback)
        if (b0 == 127) {
            return true;
        }
        // 169.254.0.0/16 (Link-local & cloud metadata 169.254.169.254)
        if (b0 == 169 && b1 == 254) {
            return true;
        }
        // 172.16.0.0/12 (RFC 1918)
        if (b0 == 172 && b1 >= 16 && b1 <= 31) {
            return true;
        }
        // 192.0.0.0/24 (IETF Protocol Assignments) and 192.0.2.0/24 (TEST-NET-1)
        if (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) {
            return true;
        }
        // 192.168.0.0/16 (RFC 1918)
        if (b0 == 192 && b1 == 168) {
            return true;
        }
        // 198.18.0.0/15 (Benchmarking)
        if (b0 == 198 && (b1 == 18 || b1 == 19)) {
            return true;
        }
        // 198.51.100.0/24 (TEST-NET-2)
        if (b0 == 198 && b1 == 51 && b2 == 100) {
            return true;
        }
        // 203.0.113.0/24 (TEST-NET-3)
        if (b0 == 203 && b1 == 0 && b2 == 113) {
            return true;
        }
        // 224.0.0.0/4 (Multicast) and 240.0.0.0/4 (Reserved + 255.255.255.255 broadcast)
        return b0 >= 224;
    }

    private boolean isUnsafeIpv6(byte[] raw) {
        int b0 = Byte.toUnsignedInt(raw[0]);
        int b1 = Byte.toUnsignedInt(raw[1]);
        int b2 = Byte.toUnsignedInt(raw[2]);
        int b3 = Byte.toUnsignedInt(raw[3]);

        // ::/96 (Unspecified, Loopback ::1, and IPv4-compatible IPv6)
        if (allZero(raw, 0, 12)) {
            return true;
        }
        // ::ffff:0:0/96 (IPv4-mapped IPv6)
        if (allZero(raw, 0, 10)
                && Byte.toUnsignedInt(raw[10]) == 0xFF
                && Byte.toUnsignedInt(raw[11]) == 0xFF) {
            return true;
        }
        // ::ffff:0:0:0/96 (IPv4-translated)
        if (allZero(raw, 0, 8)
                && Byte.toUnsignedInt(raw[8]) == 0xFF
                && Byte.toUnsignedInt(raw[9]) == 0xFF
                && raw[10] == 0
                && raw[11] == 0) {
            return true;
        }
        // 64:ff9b::/96 (NAT64 Well-Known Prefix)
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B && allZero(raw, 4, 8)) {
            return true;
        }
        // 64:ff9b:1::/48 (NAT64 Local-Use Prefix)
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B && raw[4] == 0 && raw[5] == 1) {
            return true;
        }
        // 100::/64 (Discard-Only)
        if (b0 == 0x01 && b1 == 0x00 && allZero(raw, 2, 6)) {
            return true;
        }
        // 2001:0000::/32 (Teredo)
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) {
            return true;
        }
        // 2001:2::/48 (Benchmarking)
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x02 && raw[4] == 0 && raw[5] == 0) {
            return true;
        }
        // 2001:db8::/32 (Documentation)
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) {
            return true;
        }
        // 2002::/16 (6to4 transition)
        if (b0 == 0x20 && b1 == 0x02) {
            return true;
        }
        // fc00::/7 (Unique Local Addresses, including fd00:ec2::254 cloud metadata)
        if ((b0 & 0xFE) == 0xFC) {
            return true;
        }
        // fe80::/10 (Link-local) and fec0::/10 (Site-local)
        if (b0 == 0xFE && ((b1 & 0xC0) == 0x80 || (b1 & 0xC0) == 0xC0)) {
            return true;
        }
        // ff00::/8 (Multicast)
        return b0 == 0xFF;
    }

    private boolean allZero(byte[] raw, int offset, int length) {
        for (int i = 0; i < length; i++) {
            if (raw[offset + i] != 0) {
                return false;
            }
        }
        return true;
    }

    @FunctionalInterface
    public interface DnsResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }
}
