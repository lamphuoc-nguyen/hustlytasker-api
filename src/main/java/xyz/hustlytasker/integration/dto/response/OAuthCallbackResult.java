package xyz.hustlytasker.integration.dto.response;

/**
 * Kết quả của một lượt callback OAuth — tầng service PHÂN LOẠI kết quả (thành/huỷ/lỗi), tầng
 * controller (web) build URL redirect thật sự. Không ném exception cho hai nhánh {@code CANCELLED}
 * và lỗi state/exchange đã lường trước — đó là kết quả bình thường của một luồng OAuth, không phải
 * sự cố máy chủ (xem `PROMPT_P_REMAINING.md` MỤC 3, Giai đoạn E).
 */
public record OAuthCallbackResult(Status status, String provider) {

    public enum Status { CONNECTED, CANCELLED, ERROR }

    public static OAuthCallbackResult connected(String provider) {
        return new OAuthCallbackResult(Status.CONNECTED, provider);
    }

    public static OAuthCallbackResult cancelled(String provider) {
        return new OAuthCallbackResult(Status.CANCELLED, provider);
    }

    public static OAuthCallbackResult error(String provider) {
        return new OAuthCallbackResult(Status.ERROR, provider);
    }
}
