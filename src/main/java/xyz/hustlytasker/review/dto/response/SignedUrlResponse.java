package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * RV E3/E4 — một URL GET ký ngắn hạn tới bản gốc trên R2 ({@code view-url} cho ảnh, {@code download-url} cho tải). Byte
 * không đi qua VPS: client tải thẳng từ R2 tới khi {@code expiresAt}.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SignedUrlResponse {

    private String versionId;
    private String fileName;
    private String mimeType;
    private String url;
    private LocalDateTime expiresAt;
}
