package xyz.hustlytasker.auth.audit;

/**
 * P8 Giai đoạn C (2026-09-05) — port phía {@code auth} để ghi một dòng {@code AuditLog} thật.
 *
 * <h2>Vì sao lại thêm một port nữa</h2>
 * Đây là port thứ NĂM và là port audit thứ BA, sau {@code tenant.audit.TenantAuditPort} (F16 D7) và
 * {@code user.audit.UserAuditPort} (P8 Giai đoạn B). Lý do y hệt hai lần trước: {@code portal} đã
 * khai {@code auth::service} trong {@code allowedDependencies} của nó, nên cạnh
 * {@code auth -> portal::audit} đóng vòng {@code auth <-> portal} — thứ Spring Modulith từ chối thẳng
 * bất kể cấu hình NamedInterface. Chiều bị đảo lại: {@code auth} khai interface, {@code portal} — module
 * SỞ HỮU bảng {@code AuditLog} — cung cấp bean implement.
 *
 * <p><b>Đã cân nhắc rồi bỏ hai phương án gọn hơn</b>, ghi lại để người sau không phải cân lại:
 * <ul>
 *   <li><i>Dùng lại {@code UserAuditPort}</i> — {@code auth} đã phụ thuộc {@code user} nên chỉ cần
 *       thêm {@code user::audit}, không tốn file nào. Bỏ vì cái tên sẽ thành sai: một port tên
 *       "User" mà hai module khác nhau cùng gọi thì không còn nói lên nó thuộc về ai, và javadoc của
 *       nó — nơi ghi <b>caller nào bọc, caller nào để trần</b> theo luật P7 F1 — sẽ phải phục vụ hai
 *       tập call site có lý lẽ khác nhau.</li>
 *   <li><i>Đặt interface vào {@code auth.service}</i> — package đó đã là NamedInterface và
 *       {@code portal} đã phụ thuộc nó, nên không phải sửa {@code allowedDependencies} dòng nào. Bỏ
 *       vì {@code auth::service} là API nghiệp vụ công khai của module ({@code AuthService},
 *       {@code EmailService}, {@code RateLimitService}); nhét một cổng hạ tầng vào đó làm ranh giới
 *       "cái gì là API, cái gì là dây nối" mờ đi, và mọi module phụ thuộc {@code auth::service} tự
 *       nhiên nhìn thấy nó.</li>
 * </ul>
 *
 * <p>⚠️ <b>Ba port audit gần như giống hệt nhau là một tín hiệu, không phải một mẫu đẹp.</b> Nếu có
 * module thứ TƯ cần ghi audit và lại vướng vòng, đừng chép cái này thêm lần nữa — lúc đó hãy nâng
 * interface lên {@code common} (mọi module đã phụ thuộc {@code common::*}, và {@code portal} implement
 * một lần) và cho ba port hiện có kế thừa hoặc biến mất. Việc đó là một lượt refactor riêng, đụng vào
 * code đang chạy của {@code tenant} và {@code user}, nên KHÔNG làm lẫn vào một giai đoạn tính năng.
 *
 * <p>Nguyên tắc A1 (F05) vẫn nguyên vẹn: {@code auth} KHÔNG ghi vào bảng của {@code portal} — người
 * thật sự chạy câu {@code INSERT} vẫn là {@code portal}.
 *
 * <h2>Quan hệ với logger {@code AUTH_AUDIT} đã có sẵn</h2>
 * ⚠️ {@code auth} đã có một đường audit từ F01: dòng SLF4J {@code AUTH_AUDIT.info("event=...")}. Nó
 * <b>không bị thay thế</b>. Hai đường phục vụ hai mục đích khác nhau và {@code changePassword} ghi
 * <b>cả hai</b>: dòng log đi vào hệ thống log (giữ được cả khi DB hỏng, nhưng không truy vấn được từ
 * ứng dụng), còn hàng {@code AuditLog} là thứ bộ lọc audit của P7 đọc được. Mọi hành động
 * {@code auth} khác hiện chỉ có dòng log — <b>đó là khoảng trống đã biết, không phải việc của P8</b>.
 *
 * <p><b>Caller (2026-09-05):</b>
 * <ul>
 *   <li>{@code AuthServiceImpl.changePassword} → {@code auth.password_changed} — <b>bọc</b> theo luật
 *       P7 F1 vế (a): hàng {@code User} còn nguyên và {@code lastPasswordChangedAt} chính là vết, nên
 *       mất một dòng audit không làm mất dấu việc đã xảy ra. Đúng điều D10 của checklist P8 ghi sẵn.</li>
 * </ul>
 */
public interface AuthAuditPort {

    /**
     * Ghi một dòng {@code AuditLog}. Tham số khớp 1-1 với {@code AuditLogService.record}, kể cả
     * {@code workspaceId} và {@code profileId} nullable (P7 D12).
     *
     * <p><b>Best-effort là trách nhiệm của CALLER, không phải của adapter</b> — cùng hợp đồng mà
     * {@code TenantAuditPort} và {@code UserAuditPort} đã ghi. Adapter không nuốt exception.
     *
     * <p>⚠️ Với {@code auth.password_changed} thì <b>cả hai trục tenant đều {@code null}</b>, giống
     * {@code user.profile_updated} của Giai đoạn B: đổi mật khẩu là hành động cấp tài khoản, không
     * thuộc workspace hay profile nào. Hệ cũ có truyền {@code workspaceId} vào dòng audit
     * ({@code profile-actions.ts:598}) nhưng nó chỉ là tham số điều hướng của trang đang mở, không
     * phải phạm vi của hành động — và endpoint bản port không nhận nó. Hệ quả: bộ lọc theo
     * workspace/profile của P7 KHÔNG thấy dòng này. Đó là đúng.
     */
    void record(String workspaceId, String profileId, String actorUserId,
                String action, String targetType, String targetId);
}
