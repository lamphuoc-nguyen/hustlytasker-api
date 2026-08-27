package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * F08 D3 — thân của {@code GET /api/v1/review/share/unsubscribe?token=...}, để trang xác nhận hiện
 * được "bạn sắp huỷ nhận thư cho <tên asset>" trước khi khách bấm nút.
 *
 * <p>Lý do có bước xem trước này thay vì huỷ luôn ở {@code GET} (quyết định của user 2026-08-26):
 * một số email client tự nạp trước mọi link trong thư, và một {@code GET} có tác dụng phụ sẽ huỷ
 * đăng ký hộ khách mà họ không hề bấm.
 *
 * <p>{@code email} bị che một phần — token nằm trong hộp thư của chính chủ, nhưng nếu thư bị chuyển
 * tiếp thì người thứ ba không cần đọc được địa chỉ đầy đủ để bấm nút huỷ.
 */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UnsubscribePreviewResponse {
    private String maskedEmail;
    private String assetName;
    private boolean alreadyUnsubscribed;
}
