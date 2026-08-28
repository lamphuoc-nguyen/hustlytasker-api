package xyz.hustlytasker.portal.util;

import org.springframework.web.util.HtmlUtils;

/**
 * F09 C3 {@code sanitizeClientText} (msg#28) — đường ghi VĂN BẢN TỰ DO đầu tiên của dự án đến từ một
 * người ẩn danh (khách cầm token, không có tài khoản). {@code Task.clientFeedback}/{@code TaskComment.body}
 * đều là {@code text} không ràng buộc ở DB, nên việc "sạch" hay không hoàn toàn phụ thuộc tầng ứng dụng.
 *
 * <p><b>Quyết định cụ thể hoá câu chữ mơ hồ của diagram</b> (chỉ ghi tên hàm, không tả nó làm gì):
 * <ol>
 *   <li><b>HTML-escape</b>, không phải strip thẻ. F08 D5 đã lập tiền lệ "user text được escape ở biên
 *       gửi thư"; đây là biên GHI DB tương đương — escape ngay lúc ghi thì mọi nơi đọc lại cột này sau
 *       này (dashboard nội bộ, export) đều an toàn theo mặc định, không phải nhớ escape ở từng nơi hiển
 *       thị. Escape thay vì lọc thẻ vì lọc thẻ dễ bị bypass bằng thẻ dị dạng và im lặng làm mất nghĩa của
 *       văn bản gốc; escape giữ nguyên nội dung, chỉ đổi cách trình duyệt diễn giải nó.</li>
 *   <li><b>Xoá ký tự điều khiển</b> (trừ xuống dòng/tab) — feedback nhiều dòng là hợp lệ, ký tự điều
 *       khiển khác (null byte, escape sequence) thì không có lý do hợp lệ nào trong một ô phản hồi.</li>
 *   <li><b>Trim hai đầu</b>, rồi coi chuỗi rỗng sau các bước trên là "rỗng" cho msg#29 — một chuỗi toàn
 *       khoảng trắng hoặc toàn ký tự điều khiển phải bị chặn giống hệt một chuỗi rỗng thật.</li>
 * </ol>
 *
 * <p>KHÔNG cắt độ dài ở đây — giới hạn kích thước là việc của tầng validate DTO ({@code @Size}), một mối
 * quan tâm khác (chống payload khổng lồ) với việc làm sạch nội dung.
 */
public final class PortalTextSanitizer {

    private PortalTextSanitizer() {
    }

    /** @return văn bản đã làm sạch, hoặc {@code null} nếu rỗng sau khi làm sạch (msg#29's alt). */
    public static String sanitizeClientText(String raw) {
        if (raw == null) {
            return null;
        }
        StringBuilder cleaned = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t' || !Character.isISOControl(c)) {
                cleaned.append(c);
            }
        }
        // "UTF-8" tường minh là bắt buộc, không phải trang trí: overload 1-tham số của HtmlUtils mặc
        // định ISO-8859-1 và escape MỌI ký tự ngoài ASCII an toàn thành entity — "à" thành "&agrave;",
        // "ó" thành "&oacute;", biến mọi phản hồi tiếng Việt thành một mớ entity không đọc nổi. Với
        // charset UTF-8, hàm chỉ escape đúng 5 ký tự có ý nghĩa HTML (< > & " '), giữ nguyên toàn bộ chữ
        // Việt có dấu — đúng thứ một sanitizer cho ứng dụng tiếng Việt phải làm.
        String escaped = HtmlUtils.htmlEscape(cleaned.toString().trim(), "UTF-8");
        return escaped.isBlank() ? null : escaped;
    }
}
