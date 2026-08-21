package xyz.hustlytasker.common.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ClockConfig {

    // F05 A9: makes "now" injectable so the marketplace return-window test can use Clock.fixed(...)
    // instead of Thread.sleep. systemDefaultZone() matches the LocalDateTime.now() calls already used
    // everywhere in F01-F04 — this does not change runtime behavior, only makes it testable.
    @Bean
    public Clock systemClock() {
        return Clock.systemDefaultZone();
    }
}
