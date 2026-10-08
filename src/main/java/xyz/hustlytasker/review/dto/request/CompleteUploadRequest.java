package xyz.hustlytasker.review.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/**
 * Body của D1 ({@code POST /review/uploads/{id}/complete}, sequence #18).
 *
 * <p>{@code parts} là danh sách {@code (partNumber, etag)} mà trình duyệt thu được từ chính R2 sau
 * mỗi lần PUT — server không có cách nào tự biết vì byte không đi qua nó. Với upload single-part thì
 * để rỗng: service sẽ dùng {@code headObject} để xác nhận file đã nằm trên R2 (#21).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CompleteUploadRequest {

    // OC C6 (N39(5)): @Valid trên phần tử, không trên List — HV000271 (container-level @Valid đã deprecated).
    private List<@Valid Part> parts;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Part {

        @NotNull(message = "partNumber không được để trống")
        @Positive(message = "partNumber phải lớn hơn 0")
        private Integer partNumber;

        @NotBlank(message = "etag không được để trống")
        private String etag;
    }
}
