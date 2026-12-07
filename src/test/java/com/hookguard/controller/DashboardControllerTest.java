package com.hookguard.controller;

import com.hookguard.config.SecurityConfig;
import com.hookguard.dto.DashboardStatsResponse;
import com.hookguard.entity.OrganizationRole;
import com.hookguard.security.OrganizationContext;
import com.hookguard.security.OrganizationContextResolver;
import com.hookguard.security.RestAccessDeniedHandler;
import com.hookguard.security.RestAuthenticationEntryPoint;
import com.hookguard.service.DashboardQueryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(DashboardController.class)
@Import({SecurityConfig.class, RestAuthenticationEntryPoint.class, RestAccessDeniedHandler.class})
@WithMockUser
class DashboardControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DashboardQueryService queryService;

    @MockitoBean
    private OrganizationContextResolver organizationContextResolver;

    private static final OrganizationContext ORG_CONTEXT = new OrganizationContext(1L, 10L, OrganizationRole.OWNER);

    @BeforeEach
    void setUpOrganizationContext() {
        when(organizationContextResolver.resolve(any()))
                .thenReturn(ORG_CONTEXT);
    }

    @Test
    void getStatsReturnsAllEventAndAttemptCounts() throws Exception {
        when(queryService.getDashboardStats(ORG_CONTEXT)).thenReturn(
                new DashboardStatsResponse(12, 2, 1, 3, 5, 1, 20, 5, 15)
        );

        mockMvc.perform(get("/api/dashboard/stats").header("X-Organization-Id", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEvents").value(12))
                .andExpect(jsonPath("$.pendingEvents").value(2))
                .andExpect(jsonPath("$.processingEvents").value(1))
                .andExpect(jsonPath("$.retryingEvents").value(3))
                .andExpect(jsonPath("$.deliveredEvents").value(5))
                .andExpect(jsonPath("$.deadLetterEvents").value(1))
                .andExpect(jsonPath("$.totalAttempts").value(20))
                .andExpect(jsonPath("$.successfulAttempts").value(5))
                .andExpect(jsonPath("$.failedAttempts").value(15));
    }
}
