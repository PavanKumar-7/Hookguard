package com.hookguard.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "hookguard.rate-limit")
public class RateLimitProperties {

    private boolean enabled = true;
    private int maxTrackedKeys = 10_000;

    private WindowRule loginIp = new WindowRule(30, 60);
    private WindowRule registerIp = new WindowRule(15, 600);
    private WindowRule csrfIp = new WindowRule(120, 60);
    private WindowRule webhookIp = new WindowRule(600, 60);
    private WindowRule webhookEndpoint = new WindowRule(300, 60);
    private WindowRule invitationAcceptIp = new WindowRule(20, 60);
    private LoginFailureRule loginFailure = new LoginFailureRule(5, 900, 15, 300);

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getMaxTrackedKeys() {
        return maxTrackedKeys;
    }

    public void setMaxTrackedKeys(int maxTrackedKeys) {
        this.maxTrackedKeys = maxTrackedKeys;
    }

    public WindowRule getLoginIp() {
        return loginIp;
    }

    public void setLoginIp(WindowRule loginIp) {
        this.loginIp = loginIp;
    }

    public WindowRule getRegisterIp() {
        return registerIp;
    }

    public void setRegisterIp(WindowRule registerIp) {
        this.registerIp = registerIp;
    }

    public WindowRule getCsrfIp() {
        return csrfIp;
    }

    public void setCsrfIp(WindowRule csrfIp) {
        this.csrfIp = csrfIp;
    }

    public WindowRule getWebhookIp() {
        return webhookIp;
    }

    public void setWebhookIp(WindowRule webhookIp) {
        this.webhookIp = webhookIp;
    }

    public WindowRule getWebhookEndpoint() {
        return webhookEndpoint;
    }

    public void setWebhookEndpoint(WindowRule webhookEndpoint) {
        this.webhookEndpoint = webhookEndpoint;
    }

    public WindowRule getInvitationAcceptIp() {
        return invitationAcceptIp;
    }

    public void setInvitationAcceptIp(WindowRule invitationAcceptIp) {
        this.invitationAcceptIp = invitationAcceptIp;
    }

    public LoginFailureRule getLoginFailure() {
        return loginFailure;
    }

    public void setLoginFailure(LoginFailureRule loginFailure) {
        this.loginFailure = loginFailure;
    }

    public static class WindowRule {
        private int maxRequests;
        private long windowSeconds;

        public WindowRule() {
        }

        public WindowRule(int maxRequests, long windowSeconds) {
            this.maxRequests = maxRequests;
            this.windowSeconds = windowSeconds;
        }

        public int getMaxRequests() {
            return maxRequests;
        }

        public void setMaxRequests(int maxRequests) {
            this.maxRequests = maxRequests;
        }

        public long getWindowSeconds() {
            return windowSeconds;
        }

        public void setWindowSeconds(long windowSeconds) {
            this.windowSeconds = windowSeconds;
        }
    }

    public static class LoginFailureRule {
        private int freeAttempts;
        private long windowSeconds;
        private long baseCooldownSeconds;
        private long maxCooldownSeconds;

        public LoginFailureRule() {
        }

        public LoginFailureRule(
                int freeAttempts,
                long windowSeconds,
                long baseCooldownSeconds,
                long maxCooldownSeconds
        ) {
            this.freeAttempts = freeAttempts;
            this.windowSeconds = windowSeconds;
            this.baseCooldownSeconds = baseCooldownSeconds;
            this.maxCooldownSeconds = maxCooldownSeconds;
        }

        public int getFreeAttempts() {
            return freeAttempts;
        }

        public void setFreeAttempts(int freeAttempts) {
            this.freeAttempts = freeAttempts;
        }

        public long getWindowSeconds() {
            return windowSeconds;
        }

        public void setWindowSeconds(long windowSeconds) {
            this.windowSeconds = windowSeconds;
        }

        public long getBaseCooldownSeconds() {
            return baseCooldownSeconds;
        }

        public void setBaseCooldownSeconds(long baseCooldownSeconds) {
            this.baseCooldownSeconds = baseCooldownSeconds;
        }

        public long getMaxCooldownSeconds() {
            return maxCooldownSeconds;
        }

        public void setMaxCooldownSeconds(long maxCooldownSeconds) {
            this.maxCooldownSeconds = maxCooldownSeconds;
        }
    }
}
