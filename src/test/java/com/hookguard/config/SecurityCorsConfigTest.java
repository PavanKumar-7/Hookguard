package com.hookguard.config;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecurityCorsConfigTest {

    private final SecurityConfig securityConfig = new SecurityConfig();

    @Test
    void baseProductionPropertiesDoNotFallbackToLocalhostCorsAndDevProfileConfiguresLocalhost() throws Exception {
        Resource prodPropsResource = new FileSystemResource("src/main/resources/application.properties");
        Properties baseProps = PropertiesLoaderUtils.loadProperties(prodPropsResource);
        assertThat(baseProps.getProperty("hookguard.security.cors.allowed-origins"))
                .isEqualTo("${HOOKGUARD_CORS_ALLOWED_ORIGINS}");
        assertThat(baseProps.getProperty("server.servlet.session.cookie.secure"))
                .isEqualTo("${HOOKGUARD_COOKIE_SECURE:true}");

        StandardEnvironment envWithoutCorsVar = new StandardEnvironment();
        envWithoutCorsVar.getPropertySources().addFirst(new ResourcePropertySource(prodPropsResource));
        assertThatThrownBy(() -> envWithoutCorsVar.getRequiredProperty("hookguard.security.cors.allowed-origins"))
                .hasMessageContaining("HOOKGUARD_CORS_ALLOWED_ORIGINS");

        Properties devProps = PropertiesLoaderUtils.loadProperties(new ClassPathResource("application-dev.properties"));
        assertThat(devProps.getProperty("hookguard.security.cors.allowed-origins"))
                .isEqualTo("http://localhost:5173");
        assertThat(devProps.getProperty("server.servlet.session.cookie.secure"))
                .isEqualTo("false");
    }

    @Test
    void rejectsMissingBlankEmptyCommaSeparatedAndWildcardCorsOrigins() {
        String[] invalidConfigs = {
                null,
                "",
                "   ",
                ",",
                "https://app.example.com,",
                ",https://app.example.com",
                "https://app.example.com, ,https://admin.example.com",
                "*",
                "https://app.example.com,*",
                "https://*.example.com"
        };

        for (String invalid : invalidConfigs) {
            assertThatThrownBy(() -> securityConfig.corsConfigurationSource(invalid))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("CORS allowed origins must be explicitly configured without wildcards");
        }
    }

    @Test
    void acceptsExplicitOriginsWithCredentialsAndNoWildcardPatterns() {
        CorsConfigurationSource source = securityConfig.corsConfigurationSource(
                "https://app.example.com, https://admin.example.com"
        );

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/me");
        CorsConfiguration configuration = source.getCorsConfiguration(request);

        assertThat(configuration).isNotNull();
        assertThat(configuration.getAllowedOrigins())
                .containsExactly("https://app.example.com", "https://admin.example.com");
        assertThat(configuration.getAllowedOriginPatterns()).isNullOrEmpty();
        assertThat(configuration.getAllowCredentials()).isTrue();
        assertThat(configuration.getAllowedMethods())
                .containsExactly("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");
        assertThat(configuration.getAllowedHeaders())
                .containsExactly("Content-Type", "X-XSRF-TOKEN", "X-Organization-Id");
    }
}
