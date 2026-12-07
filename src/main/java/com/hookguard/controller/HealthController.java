package com.hookguard.controller;

import com.hookguard.dto.HealthResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
public class HealthController {

    @GetMapping("/api/health")
    public HealthResponse getHealth() {
        return new HealthResponse("HookGuard", "UP", Instant.now());
    }
}
