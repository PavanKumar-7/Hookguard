package com.hookguard.config;

import com.hookguard.service.DefaultOrganizationBootstrapService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class DefaultOrganizationBootstrapRunner implements ApplicationRunner {

    private final DefaultOrganizationBootstrapService bootstrapService;

    public DefaultOrganizationBootstrapRunner(DefaultOrganizationBootstrapService bootstrapService) {
        this.bootstrapService = bootstrapService;
    }

    @Override
    public void run(ApplicationArguments args) {
        bootstrapService.bootstrapConfiguredOwner();
    }
}
