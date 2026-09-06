package xyz.hustlytasker.analytics.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.analytics.repository.LivePresenceProjection;

import java.time.LocalDateTime;

/**
 * P4 {@code B7} — một hàng của bảng "đang online".
 *
 * <h2>Tên hiển thị: {@code nickname} → {@code username} → {@code "Unknown"}</h2>
 * Lấy đúng thứ tự của hệ cũ ({@code tracking-actions.ts}, {@code getLivePresence}:
 * {@code p.user?.nickname || p.user?.username || 'Unknown'}).
 *
 * <p>⚠️ <b>KHÁC với bảng vàng của Giai đoạn C</b>, nơi thứ tự là
 * {@code displayName → nickname → username} ({@code Leaderboard.tsx}). Hai màn hình, hai luật đặt
 * tên, và chúng khác nhau thật trong hệ cũ — đừng "thống nhất cho gọn": một người có
 * {@code displayName} sẽ hiện tên khác nhau ở hai bảng, và đó là hành vi đang có. Cùng lớp bài học
 * {@code P8-9}/{@code P4-12}: một luật đọc được ở màn hình này không tự động đúng ở màn hình kia.
 *
 * <h2>{@code lastHeartbeat} trả về dạng máy đọc, không phải chuỗi đã định dạng</h2>
 * Hệ cũ trả {@code lastSeen: p.lastHeartbeat.toLocaleTimeString('vi-VN')} vì nó là server component
 * render thẳng ra HTML. Một API JSON trả chuỗi đã định dạng theo locale của <b>server</b> là ép
 * client phải parse ngược; đây đúng loại "đổi máy móc, giữ nguyên kết quả người dùng thấy" mà §1.1
 * gọi là <i>apply the change</i>. Client format lại bằng cùng locale.
 *
 * <h2>Bốn trường của {@code User}, không hơn</h2>
 * {@code username}/{@code nickname}/{@code avatarUrl}/{@code role} là đúng danh sách
 * {@code select} của hệ cũ. Không {@code email}, không {@code phoneNumber}, không cột
 * {@code payment*} — mục {@code H3}.
 */
@Data
@Builder
public class LivePresenceResponse {

    private String userId;

    /** Tên hiển thị đã áp luật {@code nickname → username → "Unknown"}. */
    private String username;

    private String avatarUrl;

    /** Role của tài khoản ({@code ADMIN}/{@code USER}/…), chuỗi như hệ cũ trả. */
    private String role;

    /** {@code ONLINE} hoặc {@code AWAY}. Xem javadoc entity về hai dead state. */
    private String status;

    /** Thời điểm heartbeat gần nhất. Client tự định dạng. */
    private LocalDateTime lastHeartbeat;

    public static LivePresenceResponse fromProjection(LivePresenceProjection p) {
        String nickname = p.getNickname() == null ? null : p.getNickname().trim();
        String username = p.getUsername() == null ? null : p.getUsername().trim();
        String displayed = !isBlank(nickname) ? nickname : (!isBlank(username) ? username : "Unknown");

        return LivePresenceResponse.builder()
                .userId(p.getUserId())
                .username(displayed)
                .avatarUrl(p.getAvatarUrl())
                // Hệ cũ: `p.user?.role || 'USER'` — role là NOT NULL trong schema nên nhánh mặc định
                // của nó không bao giờ chạy; giữ nguyên hình dạng để không phát minh trạng thái mới.
                .role(p.getRole() == null ? "USER" : p.getRole().name())
                .status(p.getStatus())
                .lastHeartbeat(p.getLastHeartbeat())
                .build();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isEmpty();
    }
}
