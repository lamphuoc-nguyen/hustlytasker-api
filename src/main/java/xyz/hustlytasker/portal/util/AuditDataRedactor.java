package xyz.hustlytasker.portal.util;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;

/**
 * P7 sequence msg#17 — {@code redactSensitive: password, token, secret thành REDACTED}.
 *
 * <h2>Phạm vi: theo TÊN KHOÁ, không theo hình dạng giá trị</h2>
 * Diagram nêu đúng ba từ khoá và chúng là tên trường, không phải mẫu chuỗi. Đoán thêm — "chuỗi 32 ký tự hex
 * trông như token", "chuỗi bắt đầu bằng {@code eyJ} là JWT" — là phát minh hành vi mà diagram không vẽ
 * (§1.1), và nó cắt cả hai chiều: bỏ sót thứ nên che, che nhầm thứ người ta cần đọc để hiểu chuyện gì đã
 * xảy ra. Khớp {@code contains}, không phân biệt hoa thường, nên {@code passwordHash},
 * {@code refreshToken}, {@code clientSecret} đều dính.
 *
 * <h2>Hôm nay chưa có gì để che, và đó KHÔNG phải lý do để xoá lớp này</h2>
 * {@code AuditLog.beforeData}/{@code afterData} được P7 Giai đoạn A map nhưng
 * {@code AuditLogService.record} không nhận chúng, nên mọi dòng hiện có đều {@code null} — quyết định
 * {@code Q-P7-3} tách bạch "mở đường đọc" khỏi "mở rộng nội dung dòng audit". Lớp này tồn tại để khi đường
 * ghi được mở, việc che đã sẵn ở đúng chỗ chứ không phải là thứ ai đó phải nhớ thêm vào. Xem
 * {@code HISTORY_CODE_REVIEWS.md} §13.3.
 *
 * <h2>Không đọc được thì che TẤT CẢ, không trả nguyên bản</h2>
 * Nếu chuỗi không parse được thành JSON, ta không biết bên trong có gì — nên không thể khẳng định nó an
 * toàn để trả ra. Trả {@code null} và ghi log. Đây là hướng fail-closed, ngược với
 * {@code PortalInvoiceServiceImpl.whitelistBilling} vốn cũng trả {@code null} khi hỏng nhưng vì lý do khác
 * (không dựng nổi DTO). Ở đây lý do là bảo mật: một khối JSON hỏng vẫn có thể chứa mật khẩu ở dạng đọc được.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AuditDataRedactor {

    /** Đúng ba từ diagram nêu. Thêm từ mới là đổi hành vi người dùng đọc — cần quyết định sản phẩm. */
    private static final List<String> SENSITIVE_KEY_FRAGMENTS = List.of("password", "token", "secret");

    static final String REDACTED = "[REDACTED]";

    /** Jackson 3 ({@code tools.jackson}) — KHÔNG phải {@code com.fasterxml.jackson} (Jackson 2), thứ chỉ
     * còn trên classpath vì {@code jjwt-jackson} kéo vào. Inject nhầm compile sạch và vỡ lúc boot context. */
    private final ObjectMapper objectMapper;

    /**
     * @param json khối {@code jsonb} thô đọc từ {@code beforeData}/{@code afterData}; {@code null} hoặc
     *             rỗng trả về {@code null}.
     * @return cùng cấu trúc JSON, mọi giá trị dưới một khoá nhạy cảm bị thay bằng {@value #REDACTED};
     *         {@code null} nếu không parse được.
     */
    public String redact(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            if (root == null || root.isNull()) {
                return null;
            }
            return objectMapper.writeValueAsString(redactNode(root));
        } catch (RuntimeException e) {
            // Không log nội dung, chỉ độ dài — in ra một khối có thể chứa mật khẩu là rò thêm một lần nữa,
            // đúng bài học OPEN_ITEMS G7 (đo độ dài, cố ý không đọc nội dung).
            log.warn("portal.audit.redact_unreadable length={}", json.length(), e);
            return null;
        }
    }

    /**
     * Đệ quy. Che theo khoá ở MỌI độ sâu — một payload lồng ({@code {"user":{"password":"x"}}}) phải bị che
     * y như payload phẳng, và mảng object cũng vậy.
     *
     * <p>Khi một khoá là nhạy cảm, cả cây con dưới nó bị thay bằng một chuỗi — không đi xuống để che từng
     * lá. Nếu ai đó ghi {@code "credentials": {"user": "an", "pass": "x"}} thì {@code user} cũng biến mất,
     * và đó là đúng: giữ lại một nửa của một khối đã được đánh dấu nhạy cảm là quyết định mà lớp này không
     * có cơ sở để tự đưa ra.
     */
    private JsonNode redactNode(JsonNode node) {
        if (node instanceof ObjectNode object) {
            ObjectNode copy = objectMapper.createObjectNode();
            for (Map.Entry<String, JsonNode> field : object.properties()) {
                if (isSensitiveKey(field.getKey())) {
                    copy.put(field.getKey(), REDACTED);
                } else {
                    copy.set(field.getKey(), redactNode(field.getValue()));
                }
            }
            return copy;
        }
        if (node instanceof ArrayNode array) {
            ArrayNode copy = objectMapper.createArrayNode();
            for (JsonNode item : array) {
                copy.add(redactNode(item));
            }
            return copy;
        }
        return node;
    }

    private static boolean isSensitiveKey(String key) {
        String lower = key.toLowerCase();
        return SENSITIVE_KEY_FRAGMENTS.stream().anyMatch(lower::contains);
    }
}
