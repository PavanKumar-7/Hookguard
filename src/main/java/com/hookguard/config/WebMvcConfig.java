package com.hookguard.config;

import com.hookguard.security.OrganizationContextArgumentResolver;
import com.hookguard.security.OrganizationContextResolver;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final ObjectProvider<OrganizationContextResolver> organizationContextResolverProvider;

    public WebMvcConfig(ObjectProvider<OrganizationContextResolver> organizationContextResolverProvider) {
        this.organizationContextResolverProvider = organizationContextResolverProvider;
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        OrganizationContextResolver resolver = organizationContextResolverProvider.getIfAvailable();
        if (resolver != null) {
            resolvers.add(new OrganizationContextArgumentResolver(resolver));
        }
    }
}
