package com.hookguard.exception;

import com.hookguard.config.SecurityConfig;
import com.hookguard.security.RestAccessDeniedHandler;
import com.hookguard.security.RestAuthenticationEntryPoint;
import jakarta.validation.constraints.Positive;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.sql.SQLException;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = GlobalExceptionHandlerTest.TestErrorController.class)
@Import({
        GlobalExceptionHandlerTest.TestErrorController.class,
        GlobalExceptionHandler.class,
        SecurityConfig.class,
        RestAuthenticationEntryPoint.class,
        RestAccessDeniedHandler.class
})
@WithMockUser
class GlobalExceptionHandlerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void missingRequiredQueryParameterReturnsBadRequestWithApiErrorResponse() throws Exception {
        mockMvc.perform(get("/test-errors/required-param"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value("Missing required parameter: filter"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());
    }

    @Test
    void constraintViolationReturnsBadRequestWithParameterMessageAndNoMethodNameLeak() throws Exception {
        mockMvc.perform(get("/test-errors/validated/0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("Bad Request"))
                .andExpect(jsonPath("$.message").value(containsString("id:")))
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(content().string(not(containsString("validatedPathVariable"))));
    }

    @Test
    void nonUniqueDataIntegrityViolationReturnsInternalServerErrorWithoutSqlDetails() throws Exception {
        mockMvc.perform(get("/test-errors/data-integrity-generic"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.error").value("Internal Server Error"))
                .andExpect(jsonPath("$.message").value("A database persistence error occurred"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(content().string(not(containsString("INSERT INTO"))))
                .andExpect(content().string(not(containsString("webhook_events"))));
    }

    @Test
    void uniqueDataIntegrityViolationReturnsConflictWithoutConstraintOrSqlDetails() throws Exception {
        mockMvc.perform(get("/test-errors/data-integrity-unique"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.error").value("Conflict"))
                .andExpect(jsonPath("$.message").value("Request conflicts with an existing resource"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(content().string(not(containsString("uk_webhook_events"))))
                .andExpect(content().string(not(containsString("23505"))));
    }

    @Test
    void mvcAccessDeniedExceptionReturnsForbiddenWithApiErrorResponseInsteadOf500() throws Exception {
        mockMvc.perform(get("/test-errors/access-denied"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"))
                .andExpect(jsonPath("$.message").value("Access denied"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(content().string(not(containsString("secret tenant detail"))));
    }

    @Test
    void filterLevelAccessDeniedReturnsForbiddenWithApiErrorResponse() throws Exception {
        mockMvc.perform(post("/test-errors/access-denied"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"))
                .andExpect(jsonPath("$.message").value("Access denied"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());
    }

    @RestController
    @Validated
    @RequestMapping("/test-errors")
    static class TestErrorController {

        @GetMapping("/required-param")
        public String requiredParam(@RequestParam String filter) {
            return filter;
        }

        @GetMapping("/validated/{id}")
        public Long validatedPathVariable(@PathVariable @Positive Long id) {
            return id;
        }

        @GetMapping("/data-integrity-generic")
        public String genericDataIntegrityError() {
            throw new DataIntegrityViolationException(
                    "could not execute statement; SQL [INSERT INTO webhook_events VALUES (...)]",
                    new SQLException("Value too long for column", "22001")
            );
        }

        @GetMapping("/data-integrity-unique")
        public String uniqueDataIntegrityError() {
            throw new DataIntegrityViolationException(
                    "could not execute statement",
                    new SQLException("Unique index or primary key violation: uk_webhook_events", "23505")
            );
        }

        @GetMapping("/access-denied")
        public String accessDeniedError() {
            throw new AccessDeniedException("secret tenant detail");
        }
    }
}
