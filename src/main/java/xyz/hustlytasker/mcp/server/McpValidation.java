package xyz.hustlytasker.mcp.server;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.util.Comparator;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Bean validation của DTO request cho tool (D-BG7-7): {@code @Valid} chỉ chạy ở controller REST, service không tự kiểm — tool
 * dựng DTO rồi gọi service thẳng thì phải tự chạy validator, nếu không ràng buộc như {@code @Size(max = 500)} của title bị bỏ qua.
 * Lỗi ⇒ {@code BAD_REQUEST} kèm từng trường, để AI tự sửa.
 */
@Component
@RequiredArgsConstructor
public class McpValidation {

    private final Validator validator;

    public <T> T valid(T request) {
        Set<ConstraintViolation<T>> violations = validator.validate(request);
        if (!violations.isEmpty()) {
            String detail = violations.stream()
                    .sorted(Comparator.comparing(v -> v.getPropertyPath().toString()))
                    .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                    .collect(Collectors.joining("; "));
            throw new AppException(ErrorCode.BAD_REQUEST, detail);
        }
        return request;
    }
}
