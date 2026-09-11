package xyz.hustlytasker.review.dto.request;

/**
 * RV G4 — khoá sắp asset của {@code GET /api/v1/review/folders/{id}/children}. Tên tham số giữ đúng 7 chuỗi hệ cũ gửi
 * ({@code name|createdAt|status|duration|sizeBytes|uploader|commentCount}); chuỗi lạ quay về {@code createdAt} như hệ cũ.
 *
 * <p>{@code expression} là biểu thức JPQL trên alias {@code a} (asset) và {@code v} (head, LEFT JOIN). Cột nullable được bọc
 * {@code COALESCE} về một giá trị lính canh để keyset so sánh được ({@code NULL} không bằng/lớn/nhỏ hơn gì cả): asset chưa có
 * head, ảnh không có {@code durationMs}, asset chưa gắn status đều đứng ở phía "nhỏ nhất". Khoá {@code uploader} sắp theo
 * {@code uploaderId} — module review không đọc tên người (§4.3).
 */
public enum ReviewChildrenSort {
    NAME("name", "lower(a.name)", ValueType.STRING),
    CREATED_AT("createdAt", "a.createdAt", ValueType.TIMESTAMP),
    STATUS("status", "COALESCE(a.statusId, '')", ValueType.STRING),
    DURATION("duration", "COALESCE(v.durationMs, -1)", ValueType.INT),
    SIZE_BYTES("sizeBytes", "COALESCE(v.sizeBytes, -1L)", ValueType.LONG),
    UPLOADER("uploader", "COALESCE(v.uploaderId, '')", ValueType.STRING),
    COMMENT_COUNT("commentCount", "COALESCE(v.commentCount, -1)", ValueType.INT);

    public enum ValueType { STRING, TIMESTAMP, INT, LONG }

    private final String param;
    private final String expression;
    private final ValueType valueType;

    ReviewChildrenSort(String param, String expression, ValueType valueType) {
        this.param = param;
        this.expression = expression;
        this.valueType = valueType;
    }

    public String param() {
        return param;
    }

    public String expression() {
        return expression;
    }

    public ValueType valueType() {
        return valueType;
    }

    public static ReviewChildrenSort fromParam(String raw) {
        if (raw != null) {
            for (ReviewChildrenSort sort : values()) {
                if (sort.param.equals(raw)) {
                    return sort;
                }
            }
        }
        return CREATED_AT;
    }
}
