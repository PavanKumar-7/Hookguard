package com.hookguard.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "hookguard.security.secret-encryption")
public class SecretEncryptionProperties {

    private String masterKey = "";
    private String keyVersion = "v1";
    private String previousKeys = "";
    private boolean allowLegacyPlaintextRead = true;
    private boolean migratePlaintextOnStartup = false;

    public String getMasterKey() {
        return masterKey;
    }

    public void setMasterKey(String masterKey) {
        this.masterKey = masterKey;
    }

    public String getKeyVersion() {
        return keyVersion;
    }

    public void setKeyVersion(String keyVersion) {
        this.keyVersion = keyVersion;
    }

    public String getPreviousKeys() {
        return previousKeys;
    }

    public void setPreviousKeys(String previousKeys) {
        this.previousKeys = previousKeys;
    }

    public boolean isAllowLegacyPlaintextRead() {
        return allowLegacyPlaintextRead;
    }

    public void setAllowLegacyPlaintextRead(boolean allowLegacyPlaintextRead) {
        this.allowLegacyPlaintextRead = allowLegacyPlaintextRead;
    }

    public boolean isMigratePlaintextOnStartup() {
        return migratePlaintextOnStartup;
    }

    public void setMigratePlaintextOnStartup(boolean migratePlaintextOnStartup) {
        this.migratePlaintextOnStartup = migratePlaintextOnStartup;
    }
}
