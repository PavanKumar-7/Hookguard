package com.hookguard.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hookguard.dto.ApiErrorResponse;
import com.hookguard.exception.PayloadTooLargeException;
import com.hookguard.service.WebhookEventService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;

/**
 * Enforces the maximum webhook payload byte limit before request-body buffering or full deserialization.
 */
public class BoundedWebhookBodyFilter extends OncePerRequestFilter {

    private final int maxPayloadBytes;
    private final ObjectMapper objectMapper;

    public BoundedWebhookBodyFilter(int maxPayloadBytes, ObjectMapper objectMapper) {
        this.maxPayloadBytes = maxPayloadBytes;
        this.objectMapper = objectMapper;
    }

    public BoundedWebhookBodyFilter(ObjectMapper objectMapper) {
        this(WebhookEventService.MAX_PAYLOAD_BYTES, objectMapper);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!HttpMethod.POST.matches(request.getMethod())) {
            return true;
        }
        String path = resolveApplicationPath(request);
        return !path.startsWith("/api/webhooks/");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        long contentLength = request.getContentLengthLong();
        if (contentLength > maxPayloadBytes) {
            writePayloadTooLargeResponse(response);
            return;
        }

        BoundedHttpServletRequestWrapper boundedRequest = new BoundedHttpServletRequestWrapper(request, maxPayloadBytes);
        filterChain.doFilter(boundedRequest, response);
    }

    private void writePayloadTooLargeResponse(HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.PAYLOAD_TOO_LARGE.value());
        response.setHeader(HttpHeaders.CONNECTION, "close");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        ApiErrorResponse error = new ApiErrorResponse(
                HttpStatus.PAYLOAD_TOO_LARGE.value(),
                HttpStatus.PAYLOAD_TOO_LARGE.getReasonPhrase(),
                "Webhook payload exceeds maximum allowed size of " + maxPayloadBytes + " bytes",
                Instant.now()
        );
        objectMapper.writeValue(response.getOutputStream(), error);
        response.flushBuffer();
    }

    private String resolveApplicationPath(HttpServletRequest request) {
        String contextPath = request.getContextPath();
        String requestUri = request.getRequestURI();
        if (contextPath != null && !contextPath.isEmpty() && requestUri.startsWith(contextPath)) {
            return requestUri.substring(contextPath.length());
        }
        return requestUri;
    }

    private static final class BoundedHttpServletRequestWrapper extends HttpServletRequestWrapper {

        private final int maxBytes;

        BoundedHttpServletRequestWrapper(HttpServletRequest request, int maxBytes) {
            super(request);
            this.maxBytes = maxBytes;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            ServletInputStream delegate = super.getInputStream();
            return new BoundedServletInputStream(delegate, maxBytes);
        }
    }

    private static final class BoundedServletInputStream extends ServletInputStream {

        private final ServletInputStream delegate;
        private final int maxBytes;
        private long bytesRead;

        BoundedServletInputStream(ServletInputStream delegate, int maxBytes) {
            this.delegate = delegate;
            this.maxBytes = maxBytes;
        }

        @Override
        public int read() throws IOException {
            int value = delegate.read();
            if (value != -1) {
                incrementAndCheck(1);
            }
            return value;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int count = delegate.read(b, off, len);
            if (count > 0) {
                incrementAndCheck(count);
            }
            return count;
        }

        private void incrementAndCheck(int delta) {
            bytesRead += delta;
            if (bytesRead > maxBytes) {
                throw new PayloadTooLargeException(
                        "Webhook payload exceeds maximum allowed size of " + maxBytes + " bytes"
                );
            }
        }

        @Override
        public boolean isFinished() {
            return delegate.isFinished();
        }

        @Override
        public boolean isReady() {
            return delegate.isReady();
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            delegate.setReadListener(readListener);
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
