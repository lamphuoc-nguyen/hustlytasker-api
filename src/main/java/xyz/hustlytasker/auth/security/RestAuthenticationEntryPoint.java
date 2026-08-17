package xyz.hustlytasker.auth.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.io.IOException;

/**
 * F01-7: SecurityConfig không có formLogin/httpBasic, nên thiếu bean này khiến Spring Security
 * rơi về Http403ForbiddenEntryPoint mặc định — mọi request thiếu/hết hạn token tới endpoint
 * authenticated() trả 403 rỗng, dù đúng ngữ nghĩa phải là 401 (chưa xác thực, hãy refresh).
 * Client không phân biệt được "hãy refresh" với "bạn không có quyền", và response không đi qua
 * GlobalExceptionHandler nên thiếu envelope ApiResponse — lệch chuẩn với toàn bộ API còn lại.
 */
@Component
@RequiredArgsConstructor
public class RestAuthenticationEntryPoint implements AuthenticationEntryPoint {

    // `tools.jackson.databind.ObjectMapper` (Jackson 3), KHÔNG PHẢI `com.fasterxml.jackson
    // .databind.ObjectMapper` (Jackson 2) — dễ nhầm vì cả 2 jar cùng có mặt trên classpath
    // (jjwt-jackson kéo Jackson 2 riêng cho việc ký JWT của chính nó, tách biệt khỏi Spring
    // MVC). Boot 4.1's spring-boot-starter-webmvc/-jackson chỉ auto-config bean Jackson 3;
    // inject nhầm loại Jackson 2 làm Spring không tìm được bean nào khớp kiểu, context chết
    // ngay lúc boot (NoSuchBeanDefinitionException), bắt được bởi mvn test ngay lập tức.
    private final ObjectMapper objectMapper;

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                          AuthenticationException authException) throws IOException {
        ErrorCode errorCode = ErrorCode.UNAUTHORIZED;
        response.setStatus(errorCode.getHttpStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(response.getWriter(), ApiResponse.builder()
                .code(errorCode.getCode())
                .message(errorCode.getMessage())
                .build());
    }
}
