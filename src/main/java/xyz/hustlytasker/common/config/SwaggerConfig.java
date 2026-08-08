package xyz.hustlytasker.common.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SwaggerConfig {

    @Bean
    public OpenAPI customOpenAPI() {
        return new OpenAPI()
                // 1. Cấu hình thông tin chung của dự án
                .info(new Info()
                        .title("HustlyTasker API")
                        .version("1.0.0")
                        .description("Tài liệu API cho hệ thống HustlyTasker")
                        .contact(new Contact()
                                .name("Nguyễn Lâm Phước")
                                .email("contact@hustlytasker.xyz")
                                .url("https://hustlytasker.xyz"))
                        .license(new License().name("Apache 2.0").url("http://springdoc.org")))
                // 2. Cấu hình bảo mật (Nút Authorize để nhập JWT Token)
                .components(new Components()
                        .addSecuritySchemes("bearer-key",
                                new SecurityScheme()
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT")
                                        .description("Nhập JWT Token của bạn vào đây để test các API cần xác thực.")))
                // 3. Áp dụng bảo mật cho toàn bộ API
                .addSecurityItem(new SecurityRequirement().addList("bearer-key"));
    }
}