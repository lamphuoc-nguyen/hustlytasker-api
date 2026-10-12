package xyz.hustlytasker.common.scheduling;

import com.zaxxer.hikari.HikariDataSource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * OC E1 (Q-OC-17 = a, OPEN_ITEMS H2) — <b>một lượt của một job {@code @Scheduled} chỉ chạy ở MỘT instance tại một thời điểm.</b>
 *
 * <h2>Chặn cái gì, không chặn cái gì</h2>
 * Trong MỘT instance, Spring không bao giờ cho một cron tự chồng lên chính nó: lượt kế tiếp chỉ được lên lịch SAU khi lượt
 * đang chạy xong ({@code ReschedulingRunnable}), pool bao nhiêu cũng vậy — đo trên Spring 7.0.9 lúc chốt Q-OC-17. Khoá này
 * vì thế chỉ có tác dụng khi có <b>từ hai instance</b> (scale ngang, deploy blue/green): hai container cùng nổ 03:00 thì chỉ
 * một container xoá workspace, một container gửi digest. Nó <b>không</b> điều phối các job KHÁC NHAU chạy song song trên
 * một instance — đó là việc của pool scheduler (OC E2).
 *
 * <p>Chỉ chặn hai lượt <b>chồng nhau về thời gian</b>. Hai instance lệch đồng hồ vài giây có thể chạy một job rất ngắn hai lần
 * nối đuôi (lượt thứ hai xin khoá sau khi lượt đầu đã nhả). Chấp nhận có chủ đích: mọi job được khoá đều idempotent (lượt
 * sau không còn gì để làm); ShedLock với {@code lockAtLeastFor} là lối đi nếu có ngày cần chặn cả trường hợp đó.
 *
 * <h2>Cơ chế</h2>
 * {@code pg_try_advisory_lock(LOCK_CLASS_ID, hashtext(jobName))} mức <b>session</b>, trên một connection RIÊNG lấy thẳng từ
 * {@link DataSource} và giữ suốt lượt chạy; thân job dùng connection/transaction của chính nó như trước. Không lấy được khoá
 * ⇒ bỏ lượt + log, không chờ. Khoá mức transaction ({@code pg_advisory_xact_lock}, 9 chỗ trong repo) không dùng được ở đây:
 * nó buộc giữ một transaction mở suốt job, kể cả qua các lời gọi Mux/R2/Paddle mà F16 D9.1 cố ý đẩy ra ngoài transaction.
 *
 * <ul>
 *   <li><b>Dạng khoá 2 số int4</b> ({@code objsubid = 2} trong {@code pg_locks}) ⇒ không gian khoá riêng, không bao giờ
 *       trùng các khoá một số {@code hashtext(key)} sẵn có dù chuỗi giống hệt.</li>
 *   <li><b>{@code autoCommit = true}</b> trên connection giữ khoá: connection nằm "idle", không "idle in transaction" suốt job.</li>
 *   <li><b>Nhả trong {@code finally}</b>, kể cả khi job ném (ngoại lệ đi tiếp như hôm nay, error handler của scheduler log).
 *       Nhả hỏng (mất kết nối giữa chừng) ⇒ evict connection khỏi Hikari: đóng session là nhả mọi khoá của nó; tuyệt đối
 *       không trả về pool một connection có thể còn giữ khoá — khoá session là tái nhập, nó sẽ không chặn lượt nào tình cờ
 *       lấy lại đúng connection đó, chỉ chặn vĩnh viễn mọi connection khác.</li>
 *   <li>Khoá tự nhả khi app chết (đóng socket = hết session) — khác ShedLock, không có {@code lockAtMostFor} phải đoán.</li>
 * </ul>
 *
 * <h2>⚠️ Chỉ đúng khi kết nối THẲNG tới Postgres</h2>
 * Prod hôm nay: Postgres 18 cùng docker-compose, kết nối trực tiếp. Nếu có ngày DB đi qua PgBouncer ở chế độ
 * <b>transaction pooling</b> (vd pooler của Neon), khoá session không còn gắn với connection phía client — lệnh xin và lệnh
 * nhả có thể rơi vào hai server connection khác nhau, khoá rò trong pooler. Lúc đó phải đổi sang ShedLock (lựa chọn (b) của
 * Q-OC-17), không vá helper này.
 *
 * <h2>Chi phí</h2>
 * Mỗi job đang chạy giữ thêm một connection rảnh trong pool Hikari (mặc định 10) — ngân sách tính ở OC E2 khi pool
 * scheduler lớn hơn 1.
 *
 * <h2>Job nào được khoá</h2>
 * Chốt Q-OC-17: purge thùng rác review, {@code AuditLogRetentionJanitor}, {@code BillingJanitor}, {@code CommentAttachmentJanitor},
 * năm cron của {@code ReviewUploadJanitor}, {@code WorkspaceHardDeleteScheduler}, {@code NotificationDigestScheduler} — phá huỷ,
 * gọi mạng, hoặc gửi thư. Thêm (status automation v2 W2, 2026-10-04): hai lượt của {@code TaskDeadlineScheduler} (quá hạn
 * hằng giờ, nhắc hạn 5 phút) — chúng gửi thư; mỗi thông báo vẫn được claim một lần trong DB, khoá chỉ bớt việc thừa. Thêm (W3):
 * {@code ClientFeedbackReopenJob} (T2) — hai instance cùng bắn sẽ để lại một hàng skip "đã huỷ" gây hiểu lầm. Cố ý KHÔNG
 * khoá: {@code AuthCleanupScheduler}, {@code NotificationCleanupScheduler}, {@code PortalShareJanitor}, {@code GuestShareJanitor}
 * (một câu {@code DELETE} theo tuổi — chạy hai lần thì lần sau xoá 0 hàng),
 * {@code ReviewPreviewJanitor} (mỗi phần tử đi qua CAS). Tên khoá là hằng {@code LOCK_*} trên chính lớp scheduler.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ScheduledJobLock {

    /** Số thứ nhất của khoá 2 số — "JOBS" theo ASCII. Đổi số này = mọi instance đang chạy mất khoá chung với bản mới. */
    public static final int LOCK_CLASS_ID = 0x4A4F4253;

    private static final String TRY_LOCK_SQL = "SELECT pg_try_advisory_lock(?, hashtext(?))";
    private static final String UNLOCK_SQL = "SELECT pg_advisory_unlock(?, hashtext(?))";

    private final DataSource dataSource;

    /**
     * Chạy {@code job} nếu không instance nào khác đang chạy {@code jobName}.
     *
     * @return {@code true} nếu job đã chạy (kể cả khi lệnh nhả khoá sau đó hỏng); {@code false} nếu bỏ lượt vì khoá đang bị
     *         giữ hoặc không lấy được connection/khoá. Ngoại lệ của chính job được ném tiếp sau khi nhả khoá.
     */
    public boolean runExclusive(String jobName, Runnable job) {
        Connection connection;
        try {
            connection = dataSource.getConnection();
        } catch (SQLException e) {
            log.error("job.lock.skipped job={} reason=no_connection", jobName, e);
            return false;
        }
        try {
            if (!tryLock(connection, jobName)) {
                log.info("job.lock.skipped job={} reason=held_elsewhere", jobName);
                return false;
            }
            try {
                job.run();
                return true;
            } finally {
                unlock(connection, jobName);
            }
        } finally {
            close(connection, jobName);
        }
    }

    private boolean tryLock(Connection connection, String jobName) {
        try {
            connection.setAutoCommit(true);
            try (PreparedStatement ps = connection.prepareStatement(TRY_LOCK_SQL)) {
                ps.setInt(1, LOCK_CLASS_ID);
                ps.setString(2, jobName);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() && rs.getBoolean(1);
                }
            }
        } catch (SQLException e) {
            log.error("job.lock.skipped job={} reason=lock_query_failed", jobName, e);
            return false;
        }
    }

    private void unlock(Connection connection, String jobName) {
        try (PreparedStatement ps = connection.prepareStatement(UNLOCK_SQL)) {
            ps.setInt(1, LOCK_CLASS_ID);
            ps.setString(2, jobName);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getBoolean(1)) {
                    return;
                }
            }
            log.warn("job.lock.unlock_not_held job={} — evict connection cho chắc", jobName);
        } catch (SQLException e) {
            log.warn("job.lock.unlock_failed job={} — evict connection (đóng session = nhả khoá)", jobName, e);
        }
        evict(connection, jobName);
    }

    private void evict(Connection connection, String jobName) {
        try {
            if (dataSource.isWrapperFor(HikariDataSource.class)) {
                dataSource.unwrap(HikariDataSource.class).evictConnection(connection);
                return;
            }
        } catch (SQLException e) {
            log.warn("job.lock.evict_failed job={}", jobName, e);
        }
        // Không phải Hikari (không xảy ra trong app này): huỷ thẳng connection vật lý để session không quay về pool nào.
        try {
            connection.abort(Runnable::run);
        } catch (SQLException e) {
            log.warn("job.lock.abort_failed job={}", jobName, e);
        }
    }

    private void close(Connection connection, String jobName) {
        try {
            connection.close();
        } catch (SQLException e) {
            log.warn("job.lock.close_failed job={}", jobName, e);
        }
    }
}
