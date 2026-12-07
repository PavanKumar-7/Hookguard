package com.hookguard.config;

import com.hookguard.exception.InvalidDestinationUrlException;
import com.hookguard.security.DestinationUrlValidator;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.InetAddress;
import java.net.UnknownHostException;

@Configuration
public class RestClientConfig {

    @Bean
    public RestClient deliveryRestClient(
            RestClient.Builder builder,
            DestinationUrlValidator destinationUrlValidator,
            @Value("${hookguard.delivery.connect-timeout-ms:3000}") long connectTimeoutMs,
            @Value("${hookguard.delivery.read-timeout-ms:5000}") long readTimeoutMs
    ) {
        DnsResolver ssrfSafeDnsResolver = new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) throws UnknownHostException {
                try {
                    return destinationUrlValidator.resolveAndValidate(host);
                } catch (InvalidDestinationUrlException ex) {
                    throw new SsrfBlockedUnknownHostException(ex.getMessage(), ex);
                }
            }

            @Override
            public String resolveCanonicalHostname(String host) throws UnknownHostException {
                InetAddress[] resolved = resolve(host);
                return resolved[0].getHostAddress();
            }
        };

        ConnectionConfig connectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.ofMilliseconds(connectTimeoutMs))
                .setSocketTimeout(Timeout.ofMilliseconds(readTimeoutMs))
                .setTimeToLive(TimeValue.ZERO_MILLISECONDS)
                .build();

        PoolingHttpClientConnectionManager connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(ssrfSafeDnsResolver)
                .setDefaultConnectionConfig(connectionConfig)
                .setMaxConnTotal(100)
                .setMaxConnPerRoute(20)
                .build();

        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.ofMilliseconds(connectTimeoutMs))
                .setResponseTimeout(Timeout.ofMilliseconds(readTimeoutMs))
                .setRedirectsEnabled(false)
                .build();

        CloseableHttpClient httpClient = HttpClients.custom()
                .setConnectionManager(connectionManager)
                .setDefaultRequestConfig(requestConfig)
                .setConnectionReuseStrategy((request, response, context) -> false)
                .disableRedirectHandling()
                .disableCookieManagement()
                .build();

        HttpComponentsClientHttpRequestFactory requestFactory = new HttpComponentsClientHttpRequestFactory(httpClient);
        return builder
                .requestFactory(requestFactory)
                .build();
    }

    public static final class SsrfBlockedUnknownHostException extends UnknownHostException {
        public SsrfBlockedUnknownHostException(String message, Throwable cause) {
            super(message);
            initCause(cause);
        }
    }
}
