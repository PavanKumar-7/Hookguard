package com.hookguard.service;

import com.hookguard.entity.WebhookEndpoint;
import com.hookguard.repository.WebhookEndpointJpaRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Safely encrypts legacy plaintext webhook signing secrets in place without altering secret values.
 */
@Service
public class SigningSecretMigrationService {

    private static final Logger log = LoggerFactory.getLogger(SigningSecretMigrationService.class);

    private final WebhookEndpointJpaRepository endpointRepository;
    private final SecretEncryptionService secretEncryptionService;

    public SigningSecretMigrationService(
            WebhookEndpointJpaRepository endpointRepository,
            SecretEncryptionService secretEncryptionService
    ) {
        this.endpointRepository = endpointRepository;
        this.secretEncryptionService = secretEncryptionService;
    }

    @Transactional
    public int migratePlaintextSecrets() {
        List<Long> candidateIds = endpointRepository.findUnencryptedEndpointIds();
        int migrated = 0;
        for (Long endpointId : candidateIds) {
            WebhookEndpoint endpoint = endpointRepository.findWithOrganizationByIdForUpdate(endpointId)
                    .orElse(null);
            if (endpoint == null) {
                continue;
            }
            String storedSecret = endpoint.getSigningSecret();
            if (!secretEncryptionService.isEncrypted(storedSecret)) {
                Long orgId = endpoint.getOrganization().getId();
                String encrypted = secretEncryptionService.encrypt(storedSecret, orgId);
                endpoint.setSigningSecret(encrypted);
                endpointRepository.saveAndFlush(endpoint);
                migrated++;
            }
        }
        if (migrated > 0) {
            log.info("Encrypted {} legacy plaintext webhook signing secret(s) at rest", migrated);
        }
        return migrated;
    }
}
