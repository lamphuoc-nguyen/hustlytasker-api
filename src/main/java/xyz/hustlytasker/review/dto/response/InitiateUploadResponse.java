package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Trả về từ C1/C2 (sequence #13). Đây là toàn bộ thứ trình duyệt cần để tự bắn file lên R2 —
 * server không tham gia tiếp cho tới lúc {@code complete}.
 *
 * <p>{@code reused=true} nghĩa là request này trùng {@code Idempotency-Key} với một phiên đang mở, và
 * đây là URL ĐƯỢC KÝ LẠI cho phiên cũ chứ không phải phiên mới (#16). Client dùng nó để biết mình
 * đang tiếp tục chứ không phải bắt đầu lại.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InitiateUploadResponse {

    private String assetId;
    private String versionId;
    private Integer versionNumber;
    private String uploadSessionId;
    private Integer partSizeBytes;
    private Integer partsTotal;
    private List<PresignedPart> parts;
    /**
     * OC C5 (N40(6) · Q-OC-10 = (b)) — header trình duyệt PHẢI gửi y nguyên khi PUT lên {@code parts[].url}, vì chúng nằm trong
     * chữ ký. Một part: {@code {"Content-Type": <mime đã chuẩn hoá>}} — không phải {@code file.type} thô (ảnh được chuẩn hoá theo
     * allowlist); gửi khác ⇒ R2 403 {@code SignatureDoesNotMatch} không kèm header CORS, trình duyệt báo nhầm thành lỗi CORS.
     * Multipart: map rỗng (part chỉ ký {@code host}). Luôn có mặt, không bao giờ {@code null}.
     */
    private Map<String, String> requiredHeaders;
    private LocalDateTime expiresAt;
    private boolean reused;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class PresignedPart {
        private Integer partNumber;
        private String url;
    }
}
