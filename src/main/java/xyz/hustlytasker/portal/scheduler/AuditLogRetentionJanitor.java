package xyz.hustlytasker.portal.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.scheduling.ScheduledJobLock;
import xyz.hustlytasker.portal.config.AuditRetentionProperties;
import xyz.hustlytasker.portal.config.AuditRetentionProperties.Mode;
import xyz.hustlytasker.portal.repository.AuditLogRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;

/**
 * BG4 / N18 (2026-09-15) — cron <b>#16</b>: giữ {@code AuditLog} đúng cửa sổ "nhật ký" bán trên bảng giá (30 / 90 / 365 ngày
 * theo {@code Plan.retentionDays}). Trước BG4 bảng này không có retention nào cả (N18).
 *
 * <h2>Luật (D-BG-7)</h2>
 * <ul>
 *   <li>Cửa sổ theo <b>profile có gói hiệu lực</b> ({@link EntitlementsService#retentionDaysByProfile()} — ACTIVE/GRACE, H24
 *       gói giữ lại), sàn {@code app.audit.retention.min-days}.</li>
 *   <li>Một hàng thuộc profile khi {@code profileId} khớp <b>hoặc</b> {@code workspaceId} thuộc workspace của profile đó —
 *       hàng cấp workspace có thể không mang {@code profileId} (V14 chỉ thêm trục thứ hai cho hàng cấp profile).</li>
 *   <li>Hàng không thuộc profile nào (đăng nhập, hệ thống: cả hai cột null) và profile <b>không có gói</b>: <b>không đụng</b> —
 *       không có luật nào để áp, giữ là an toàn.</li>
 *   <li>Mỗi profile một transaction (repository {@code @Modifying @Transactional}); một profile hỏng không cuốn cả lượt.</li>
 *   <li>{@link Mode#DRY_RUN} (mặc định, Q-BG-3 = (a)) chỉ đếm và log — dòng log ở mức INFO kể cả khi 0, vì "đã quét, không có
 *       gì" và "chưa từng chạy" là hai chuyện khác nhau.</li>
 * </ul>
 *
 * <p>03:40 UTC — cùng khung 03h với các cron dọn dẹp khác (auth 03:00, notification 03:20, portal unlock 03:50) nhưng khác
 * phút, vì pool scheduler chỉ có 1 thread (D13/H20).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuditLogRetentionJanitor {

    /** OC E1 — tên khoá {@code ScheduledJobLock}: một lượt retention trên toàn cụm. */
    public static final String LOCK_RETENTION = "portal.audit-log-retention";

    private final AuditLogRepository auditLogRepository;
    private final EntitlementsService entitlementsService;
    private final AuditRetentionProperties properties;
    private final Clock clock;
    private final ScheduledJobLock jobLock;

    /** Kết quả một lượt — không có HTTP response nào, đây là thứ test và log đọc. */
    public record Report(Mode mode, int profilesSwept, long wouldDelete, int deleted, int failures) {
    }

    @Scheduled(cron = "0 40 3 * * *", zone = "UTC")
    public void purgeExpiredAuditLogs() {
        jobLock.runExclusive(LOCK_RETENTION, this::sweep);
    }

    public Report sweep() {
        Mode mode = properties.getMode();
        // D3 (F16): pin UTC cho phép trừ ngày, không chỉ cho giờ nổ của @Scheduled.
        LocalDateTime now = LocalDateTime.now(clock.withZone(ZoneOffset.UTC));
        Map<String, Integer> retention = entitlementsService.retentionDaysByProfile();
        int profilesSwept = 0;
        long wouldDelete = 0;
        int deleted = 0;
        int failures = 0;
        for (Map.Entry<String, Integer> e : retention.entrySet()) {
            int days = Math.max(properties.getMinDays(), e.getValue());
            LocalDateTime cutoff = now.minusDays(days);
            try {
                if (mode == Mode.EXECUTE) {
                    // Repository @Modifying @Transactional: mỗi profile một transaction, hỏng ở đâu chỉ mất profile đó.
                    deleted += auditLogRepository.deleteExpiredForProfile(e.getKey(), cutoff);
                } else {
                    wouldDelete += auditLogRepository.countExpiredForProfile(e.getKey(), cutoff);
                }
                profilesSwept++;
            } catch (RuntimeException ex) {
                failures++;
                log.error("BG4 audit-retention: profile {} (cửa sổ {} ngày) hỏng", e.getKey(), days, ex);
            }
        }
        // Log cả khi 0: "đã quét, không có gì" và "chưa từng chạy" là hai chuyện khác nhau (khuôn F16 D4).
        if (mode == Mode.EXECUTE) {
            log.warn("BG4 audit-retention (EXECUTE): đã xoá {} hàng AuditLog quá cửa sổ gói trên {} profile có gói; {} profile hỏng",
                    deleted, profilesSwept, failures);
        } else {
            log.info("BG4 audit-retention (DRY-RUN, KHÔNG xoá gì — Q-BG-3): {} hàng AuditLog quá cửa sổ gói sẽ bị xoá trên {} profile có gói; "
                            + "{} profile hỏng. Bật AUDIT_RETENTION_MODE=EXECUTE sau vài lượt số thật",
                    wouldDelete, profilesSwept, failures);
        }
        return new Report(mode, profilesSwept, wouldDelete, deleted, failures);
    }
}
