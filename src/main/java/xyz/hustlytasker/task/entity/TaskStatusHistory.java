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
 * Một dòng lịch sử đổi {@code Task.status}. Đối chiếu V7__task_status_guardrail_and_history.sql.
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
 */
@Entity
@Table(name = "\"TaskStatusHistory\"", schema = "public")
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskStatusHistory {

    /** Ai/cái gì gây ra chuyển trạng thái — mã ASCII máy đọc, KHÔNG dịch sang tiếng Việt (xem migration). */
    public enum Source {
        /** Nhân viên thao tác qua endpoint nội bộ (F04/F07). */
        INTERNAL,
        /** Khách thao tác qua {@code /r/} (F08). */
        GUEST,
        /** Cron/janitor tự chuyển trạng thái, không ai bấm nút (vd F06 janitor F3 → sync ngược Task). */
        SYSTEM
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "\"taskId\"", nullable = false)
    private String taskId;

    /** Null cho dòng đầu tiên của một task (lúc tạo, chưa có "trước đó" nào để ghi). */
    @Column(name = "\"fromStatus\"")
    private String fromStatus;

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
}
