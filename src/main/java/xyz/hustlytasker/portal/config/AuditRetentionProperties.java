package xyz.hustlytasker.portal.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * BG4 (Q-BG-3 = (a), 2026-09-15) — retention {@code AuditLog} theo gói. Xem {@code AuditLogRetentionJanitor}.
 *
 * <p>Khác H16 (purge thùng rác review: hằng {@code DRY_RUN} viết cứng trong code, cố ý không có cờ) — ở đây một biến
 * môi trường là đủ, vì xoá {@code AuditLog} không chạm hệ ngoài nào (không Mux, không R2), chỉ một bảng và không cascade.
 * Nhưng vẫn không hoàn tác được, nên mặc định là {@link Mode#DRY_RUN}: log số hàng sẽ xoá mỗi đêm, bật {@link Mode#EXECUTE}
 * sau vài lượt log số thật.
 */
@Component
@ConfigurationProperties(prefix = "app.audit.retention")
@Getter
@Setter
public class AuditRetentionProperties {

    public enum Mode {
        DRY_RUN,
        EXECUTE
    }

    private Mode mode = Mode.DRY_RUN;

    /** Sàn cửa sổ (D-BG-6): không profile nào bị xoá nhật ký sớm hơn ngần này ngày dù {@code Plan.retentionDays} nhỏ hơn. */
    private int minDays = 30;
}
