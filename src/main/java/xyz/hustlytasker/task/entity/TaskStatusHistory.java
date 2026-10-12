package xyz.hustlytasker.task.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Một dòng lịch sử đổi {@code Task.status}. Đối chiếu V7__task_status_guardrail_and_history.sql và
 * V67__task_status_history_v2.sql.
 *
 * <p><b>Immutable — chỉ insert, không update/delete ở bất cứ đâu trong app.</b> Đây là bảng riêng
 * cho lịch sử status (quyết định F07 2026-08-25), không dùng {@code ReviewActivity}: bảng đó
 * {@code meta} là {@code jsonb} tự do, đủ cho activity feed nhưng không đủ chặt cho một audit trail
 * mà F13 · Payroll gián tiếp phụ thuộc (qua {@code COMPLETED}); cũng không dùng {@code AuditLog} —
 * đó là log bảo mật, trộn lịch sử nghiệp vụ vào sẽ làm loãng cả hai.
 *
 * <p><b>Không có setter</b> (cố ý, khác mọi entity khác của dự án): một dòng lịch sử được tạo ra
 * xong là xong, không có lý do nghiệp vụ nào để sửa nó sau khi đã ghi. Muốn "sửa" một dòng sai thì
 * insert thêm một dòng đính chính, không update dòng cũ — đúng bản chất audit trail.
 *
 * <p><b>Spec v2 §14 (V67):</b> một dòng cũng có thể là {@link Outcome#SKIPPED} — "automation đã xét mà không đổi,
 * vì ...". Mọi chỗ đọc bảng này với nghĩa "task đã từng VÀO status X" (gửi khách, lần vào A5 cuối...) phải lọc
 * {@code outcome = CHANGED}, nếu không một dòng bỏ qua "T1 không được gửi khách" sẽ bị đọc thành "đã gửi khách".
 * Mọi dòng mới đi qua một chỗ duy nhất: {@code task.util.TaskStatusRecorder}.
 */
@Entity
@Table(name = "\"TaskStatusHistory\"", schema = "public")
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskStatusHistory {

    /**
     * {@code reason} of a rollover copy's first row ({@link Trigger#ROLLOVER}), followed by the id of the task it carries
     * on. Read back in SQL by the deadline sweep, which no longer sweeps that source (TaskDeadlineSweepRepository) — an
     * index of V68 serves exactly that lookup.
     */
    public static final String REASON_ROLLED_OVER_FROM = "rolledOverFrom:";

    /**
     * Ai/cái gì gây ra chuyển trạng thái — mã ASCII máy đọc, KHÔNG dịch sang tiếng Việt (xem migration).
     * Cột cũ (V7), vẫn được ghi trên mọi dòng mới vì {@code source} còn có người đọc; {@link ActorType} +
     * {@link Trigger} là bản chi tiết của nó.
     */
    public enum Source {
        /** Nhân viên thao tác qua endpoint nội bộ (F04/F07). */
        INTERNAL,
        /** Khách thao tác qua {@code /r/} (F08). */
        GUEST,
        /** Cron/janitor tự chuyển trạng thái, không ai bấm nút (vd F06 janitor F3 → sync ngược Task). */
        SYSTEM
    }

    /** §14 "Kết quả": đã đổi thật, hay automation đã xét rồi bỏ qua. */
    public enum Outcome {
        CHANGED,
        SKIPPED
    }

    /**
     * §14 "Lý do bỏ qua" — chỉ có trên dòng {@link Outcome#SKIPPED} (CHECK của V67 ép đúng điều đó).
     * Thêm giá trị mới không cần migration (cột không có CHECK danh sách — xem V67).
     */
    public enum SkipReason {
        /** R1: task đã Hoàn tất / Đã huỷ / lưu trữ — sự kiện tự động không mở lại. */
        TASK_CLOSED,
        /** R2: status hiện tại không nằm trong danh sách bước trước hợp lệ của cạnh này. */
        NOT_A_VALID_PREDECESSOR,
        /** R7: thua khoá lạc quan — ai đó vừa đổi task cùng lúc. */
        LOST_OPTIMISTIC_LOCK,
        /** §9.1 bước 3: bản/asset đã vào thùng rác khi sự kiện tới. */
        VERSION_TRASHED,
        /** Công tắc của automation này đang tắt (chỉ ghi khi sự kiện đã xảy ra và công tắc lẽ ra đã hành động). */
        SWITCH_OFF,
        /** R11: người kích hoạt không tự làm được bước đó bằng tay. */
        NOT_PERMITTED,
        /** Task đã ở đúng status đích. */
        ALREADY_IN_STATE,
        OTHER
    }

    /** §14 "Nguồn kích hoạt". Thêm giá trị mới không cần migration (cột không có CHECK danh sách — xem V67). */
    public enum Trigger {
        /** Video/ảnh xử lý xong (Mux READY). */
        VIDEO_READY,
        /** Khách bấm "Request changes" trên link {@code /r/}. */
        CLIENT_REQUEST_CHANGES,
        /** Khách bấm "Approve" trên link {@code /r/}. */
        CLIENT_APPROVE,
        /** Khách im lặng sau bình luận (T2, 30 phút). */
        CLIENT_SILENCE,
        /** Cron hạn chót (D1/C3). */
        CRON_DEADLINE,
        /** Cron task đứng yên (T5). */
        CRON_IDLE,
        TIMER,
        /** Đổi status bằng tay (menu, hoặc mọi đường không nói rõ hơn). */
        MANUAL,
        /** Kéo thả trên bảng. */
        DRAG,
        /** Thao tác hàng loạt. */
        BULK,
        /** AI/MCP gọi thay người dùng sở hữu token. */
        AI,
        /** Khách quyết định qua client portal ({@code /portal/share}). */
        PORTAL,
        /** Chép task sang workspace tháng mới. */
        ROLLOVER,
        /** Giao / thu hồi task (status đi theo người nhận, R4). */
        ASSIGNMENT,
        /** Nhận / trả task ở phiên chợ. */
        MARKETPLACE,
        /** Nút dẫn đường trên trang review (Approve and send, Confirm fix done, Feedback done, Hoàn tất, duyệt output). */
        GUIDED_BUTTON,
        OTHER
    }

    /**
     * §14 "Công tắc gây ra" — null cho thao tác tay. {@code ALWAYS_ON} = bước luôn bật không có công tắc (§7.5, vd V7
     * thu hồi link khách khi có bản mới). Thêm giá trị mới không cần migration.
     */
    public enum SwitchCode {
        C1, C2, C3, T1, T2, T3, T4, T5, ALWAYS_ON
    }

    /** §14 "Ai": nhân viên, khách, hệ thống, hay AI (MCP, chạy dưới tên chủ token — {@code changedByUserId}). */
    public enum ActorType {
        USER,
        CLIENT,
        SYSTEM,
        AI
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "\"taskId\"", nullable = false)
    private String taskId;

    /** Null cho dòng đầu tiên của một task (lúc tạo, chưa có "trước đó" nào để ghi). */
    @Column(name = "\"fromStatus\"")
    private String fromStatus;

    /** Dòng {@link Outcome#SKIPPED}: status mà automation ĐỊNH chuyển tới, không phải status hiện tại. */
    @Column(name = "\"toStatus\"", nullable = false)
    private String toStatus;

    /** KHÔNG có FK — đúng khuôn {@code ReviewActivity.actorUserId}: audit trail phải sống sót qua
     *  việc xoá tài khoản người thực hiện, không được cascade mất theo hay bị chặn xoá vì nó. */
    @Column(name = "\"changedByUserId\"")
    private String changedByUserId;

    @Column(name = "\"changedByGuestSessionId\"")
    private String changedByGuestSessionId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "text")
    private Source source;

    /** Lý do đọc được, nếu có (vd lý do Mux errored được forward, hoặc ghi chú của admin khi từ chối). */
    @Column(columnDefinition = "text")
    private String reason;

    @Column(name = "\"createdAt\"", nullable = false)
    private LocalDateTime createdAt;

    // ---- V67 (spec v2 §14). Dòng cũ: outcome = CHANGED, các cột còn lại V67 điền bù hết mức suy được.

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "text")
    private Outcome outcome = Outcome.CHANGED;

    @Enumerated(EnumType.STRING)
    @Column(name = "\"skipReason\"", columnDefinition = "text")
    private SkipReason skipReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "\"trigger\"", columnDefinition = "text")
    private Trigger trigger;

    @Enumerated(EnumType.STRING)
    @Column(name = "\"switchCode\"", columnDefinition = "text")
    private SwitchCode switchCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "\"actorType\"", columnDefinition = "text")
    private ActorType actorType;

    /**
     * Ảnh chụp danh tính lúc ghi. Với khách đây là tên + email họ TỰ KHAI trên link — {@code GuestSession} có thể bị
     * xoá (FK SET NULL) nhưng "ai đã bấm" thì phải còn.
     */
    @Column(name = "\"actorName\"", columnDefinition = "text")
    private String actorName;

    @Column(name = "\"actorEmail\"", columnDefinition = "text")
    private String actorEmail;

    /** Asset/bản liên quan — không FK, như {@code changedByUserId}: lịch sử sống lâu hơn file. */
    @Column(name = "\"assetId\"", columnDefinition = "text")
    private String assetId;

    @Column(name = "\"versionId\"", columnDefinition = "text")
    private String versionId;

    @Column(name = "\"versionNumber\"")
    private Integer versionNumber;

    /**
     * R8 cho dòng bỏ qua: danh tính của sự kiện kích hoạt (vd versionId của lần READY, hạn chót đã trôi qua). Cùng một
     * sự kiện xử lý lại không ghi thêm dòng bỏ qua thứ hai. Dòng CHANGED không cần — CAS đã bảo đảm chỉ đổi một lần.
     */
    @Column(name = "\"eventKey\"", columnDefinition = "text")
    private String eventKey;
}
