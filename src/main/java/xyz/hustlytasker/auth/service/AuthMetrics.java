package xyz.hustlytasker.auth.service;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AuthMetrics {
    
    private final MeterRegistry registry;

    public void recordLoginSuccess() {
        registry.counter("auth.login.success").increment();
    }

    public void recordLoginFailed() {
        registry.counter("auth.login.failed").increment();
    }

    public void recordAccountLocked() {
        registry.counter("auth.account.locked").increment();
    }

    public void recordRefreshTokenReuse() {
        registry.counter("auth.refresh_token.reuse").increment();
    }
}
