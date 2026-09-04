package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;
import xyz.hustlytasker.portal.entity.AuditLog;

import java.time.LocalDateTime;

/**
 * F11 msg#7's {@code auditLog(EVENT_LABELS)} — một dòng sự kiện hệ thống (giao việc, đổi trạng thái, ...)
 * interleave cùng bình luận trên {@code getTaskActivityFeed}. Không dựng nhãn tiếng Việt ở đây: diagram chỉ
 * ghi tên biến {@code EVENT_LABELS} chứ không vẽ ra bảng ánh xạ, nên việc {@code action} (chuỗi thô, ví dụ
 * {@code "task.assigned"}) dịch thành nhãn hiển thị nào là việc của tầng service khi build (Giai đoạn C),
 * không đoán trước ở DTO.
 *
 * <h2>⚠️ DTO này LUÔN rỗng trên thực tế — và lý do đã ĐỔI kể từ khi câu dưới được viết</h2>
 *
 * <p>Câu gốc của F11 là <i>"luôn rỗng cho tới khi có code thật ghi vào {@code AuditLog}"</i>. Điều kiện đó
 * <b>đã được thoả từ F13 (2026-08-30)</b>: hôm nay có 15 điểm ghi thật, trải trên năm module. Nhưng feed
 * vẫn rỗng, vì một lý do KHÁC hẳn: {@code getTaskActivityFeed} lọc theo {@code targetType}, và
 * <b>không điểm ghi nào dùng {@code targetType = "Task"}</b>. Tám giá trị đang được ghi là
 * {@code BillingProfile}, {@code BonusConfig}, {@code Client}, {@code ClientShareLink}, {@code Payment},
 * {@code Payroll}, {@code PayrollLock}, {@code Workspace}.
 *
 * <p><b>Đây là GIỚI HẠN ĐÃ BIẾT, được chủ dự án chốt giữ nguyên (P7 F2, 2026-09-03), không phải việc chưa
 * làm.</b> Ghi audit cho vòng đời Task sẽ THÊM dữ liệu người dùng nhìn thấy trên feed — thứ §1.1 xếp vào
 * loại phải có quyết định sản phẩm, và quyết định đó là "không, chưa". Đừng "sửa" bằng cách thêm một
 * writer {@code Task}; và cũng đừng xoá lớp này như code chết — cả hai đều là quyết định của chủ dự án.
 *
 * <p>Xem {@code HISTORY_CODE_REVIEWS.md} §13.1 (P7-1) và {@code P7_AUDIT_LOG_CHECKLIST.md} §5 Giai đoạn F.
 */
@Builder
public record TaskActivityEventResponse(
        Long id,
        String action,
        String actorUserId,
        LocalDateTime createdAt
) {
    public static TaskActivityEventResponse fromEntity(AuditLog log) {
        return TaskActivityEventResponse.builder()
                .id(log.getId())
                .action(log.getAction())
                .actorUserId(log.getActorUserId())
                .createdAt(log.getCreatedAt())
                .build();
    }
}
