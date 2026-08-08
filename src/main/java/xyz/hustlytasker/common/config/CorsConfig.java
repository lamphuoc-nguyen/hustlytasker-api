package xyz.hustlytasker.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class CorsConfig implements WebMvcConfigurer {

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**") // Áp dụng cho mọi API
                .allowedOriginPatterns("*") // Cho phép mọi domain (Tạm thời khi dev) - Lên Prod sẽ đổi thành domain của frontend
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS") // Các method được phép
                .allowedHeaders("*") // Cho phép mọi header (kể cả Authorization chứa token)
                .allowCredentials(true) // Cho phép gửi cookie/token
                .maxAge(3600); // Cache cấu hình này trong 1 giờ để giảm tải cho server
    }
}