package com.hookguard.config;

import com.hookguard.service.SigningSecretMigrationService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

@Configuration
@EnableConfigurationProperties(SecretEncryptionProperties.class)
public class SecretEncryptionConfig {

    @Component
    @ConditionalOnProperty(
            name = "hookguard.security.secret-encryption.migrate-plaintext-on-startup",
            havingValue = "true"
    )
    public static class SigningSecretMigrationRunner implements ApplicationRunner {

        private final SigningSecretMigrationService migrationService;

        public SigningSecretMigrationRunner(SigningSecretMigrationService migrationService) {
            this.migrationService = migrationService;
        }

        @Override
        public void run(ApplicationArguments args) {
            migrationService.migratePlaintextSecrets();
        }
    }
}
