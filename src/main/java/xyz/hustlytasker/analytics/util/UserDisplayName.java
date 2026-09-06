package xyz.hustlytasker.analytics.util;

import xyz.hustlytasker.user.entity.User;

/**
 * P4 — luật đặt tên hiển thị, <b>đặt tên theo LUẬT chứ không theo khái niệm</b>.
 *
 * <h2>⚠️ Đọc {@code P4-17} trước khi thêm method vào đây</h2>
 * P4 có BA màn hình hiển thị tên người dùng và chúng <b>không dùng chung một luật</b>:
 *
 * <table border="1">
 *   <caption>Màn hình × luật</caption>
 *   <tr><th>Màn hình</th><th>Luật</th><th>Ở đâu</th></tr>
 *   <tr><td>Bảng vàng (Giai đoạn C)</td><td>{@code displayName → nickname → username}</td>
 *       <td>{@link #displayNameFirst} — {@code [L17]} của hệ cũ</td></tr>
 *   <tr><td>Bảng phân tích (Giai đoạn D)</td><td>{@code displayName → nickname → username}</td>
 *       <td>{@link #displayNameFirst} — cùng {@code [L17]}, cùng một lượt sửa của hệ cũ</td></tr>
 *   <tr><td>Bảng "đang online" (Giai đoạn B)</td><td><b>{@code nickname → username → "Unknown"}</b></td>
 *       <td><b>KHÔNG ở đây</b> — {@code LivePresenceResponse.fromProjection}</td></tr>
 *   <tr><td>"Ghi nhận bởi" trên hồ sơ vi phạm (Giai đoạn E)</td>
 *       <td><b>{@code nickname → username → "Hệ thống"}</b></td>
 *       <td>{@link #nicknameFirstOrSystem}</td></tr>
 *   <tr><td>Nhật ký sự kiện (Giai đoạn F)</td>
 *       <td><b>{@code nickname → username → "Guest"}</b></td>
 *       <td>{@link #nicknameFirstOrGuest}</td></tr>
 * </table>

 * <p>⚠️ <b>BỐN luật, và ba trong bốn khác nhau đúng một chuỗi dự phòng.</b> Giai đoạn F thêm luật
 * thứ tư ({@code "Guest"}) và nó làm cho cám dỗ gộp mạnh hơn hẳn — ba method chỉ khác nhau một hằng
 * số thì "rõ ràng" nên thành một method có tham số. <b>Đừng.</b> Xem {@code P4-30}: bốn luật này
 * thuộc bốn màn hình do bốn lượt sửa khác nhau của hệ cũ sinh ra, và chúng độc lập — gộp lại là biến
 * bốn hợp đồng thành một chỗ sửa, nơi đổi mặc định của màn này im lặng đổi luôn ba màn kia. Một {@code nicknameFirst(user,
 * fallback)} sẽ trông gọn hơn hẳn, nhưng nó biến hai hợp đồng độc lập thành một chỗ sửa: đổi mặc định
 * của bảng hiện diện là đổi luôn dòng "Ghi nhận bởi", và không test nào ở màn kia đỏ. Cùng lý lẽ
 * {@code P4-12}/{@code P4-17}: hai thứ giống nhau tới 90% vẫn là hai thứ.
 *
 * <p>Lớp này gom đúng luật <b>thứ nhất</b>, dùng bởi đúng hai màn hình chia sẻ nó thật. Luật của
 * bảng hiện diện cố ý <b>không</b> được kéo vào đây: một người có {@code displayName} hiện hai tên
 * khác nhau ở hai bảng, và đó là hành vi đang chạy mà §1.1 cấm "thống nhất cho gọn". Tên method vì
 * thế mô tả LUẬT ({@code displayNameFirst}) chứ không phải khái niệm ("tên hiển thị của user") —
 * một method tên {@code of(User)} sẽ mời gọi đúng lượt gộp sai đó.
 */
public final class UserDisplayName {

    private UserDisplayName() {
    }

    /**
     * {@code [L17]} của hệ cũ: {@code u.displayName?.trim() || u.nickname?.trim() || u.username}.
     * Chuỗi chỉ có khoảng trắng bị coi như rỗng (đó là ý nghĩa của {@code .trim() ||} trong JS), nên
     * một {@code displayName} là {@code "   "} rơi xuống {@code nickname} chứ không hiện ra dòng
     * trắng.
     *
     * <p>Không bao giờ trả về email — luật {@code C2b}.
     */
    public static String displayNameFirst(User user) {
        String displayName = trimToNull(user.getDisplayName());
        if (displayName != null) {
            return displayName;
        }
        String nickname = trimToNull(user.getNickname());
        if (nickname != null) {
            return nickname;
        }
        return user.getUsername();
    }

    /**
     * Hệ cũ ({@code getStaffErrorLogsDetail}): {@code log.detectedBy?.nickname ||
     * log.detectedBy?.username || 'Hệ thống'}.
     *
     * <p>⚠️ <b>KHÔNG {@code .trim()}</b>, khác {@link #displayNameFirst} — hệ cũ chỉ dùng {@code ||}
     * trần ở đây. Chuỗi rỗng vẫn falsy trong JS nên nó rơi xuống bậc sau; một chuỗi toàn khoảng trắng
     * thì KHÔNG, và sẽ hiện ra một ô trống. Đó là hành vi đang chạy.
     *
     * <p><b>Chuỗi "Hệ thống" gần như không bao giờ hiện ra</b>: {@code ErrorLog.detectedById} là
     * {@code NOT NULL} với FK {@code ON DELETE RESTRICT}, nên người phát hiện luôn tồn tại. Nó chỉ
     * còn là bậc cuối cho trường hợp cả {@code nickname} lẫn {@code username} đều rỗng. Giữ lại vì
     * bỏ đi thì bậc cuối thành {@code null} và UI hiện chữ "null" — dở hơn hẳn.
     *
     * @param nickname có thể {@code null}
     * @param username có thể {@code null} về mặt kiểu, tuy cột là {@code NOT NULL}
     */
    public static String nicknameFirstOrSystem(String nickname, String username) {
        if (nickname != null && !nickname.isEmpty()) {
            return nickname;
        }
        if (username != null && !username.isEmpty()) {
            return username;
        }
        return "Hệ thống";
    }

    /**
     * Hệ cũ ({@code getRecentEventLogs}): {@code l.user?.nickname || l.user?.username || 'Guest'}.
     *
     * <p>⚠️ <b>KHÔNG {@code .trim()}</b>, cùng lý do {@link #nicknameFirstOrSystem}: hệ cũ dùng
     * {@code ||} trần ở đây.
     *
     * <p><b>Khác ba luật kia, bậc dự phòng của luật này CHẠY THẬT và chạy thường xuyên.</b>
     * {@code Event.userId} nullable với FK {@code ON DELETE SET NULL}, và đo trên Neon 2026-09-06:
     * <b>14/14 hàng {@code Event} có {@code userId IS NULL}</b> — hệ cũ ghi sự kiện mà không cần
     * đăng nhập. Nên {@code "Guest"} là thứ 100% dữ liệu lịch sử sẽ hiện ra. Đường ghi của bản port
     * đòi đăng nhập nên hàng MỚI luôn có người thực hiện; bậc này tồn tại cho dữ liệu cũ, không phải
     * cho một khái niệm "khách" mà bản port có.
     *
     * @param nickname có thể {@code null}
     * @param username có thể {@code null} — cả khi {@code Event.userId} rỗng thì {@code LEFT JOIN}
     *                 cho cả hai đều {@code null}
     */
    public static String nicknameFirstOrGuest(String nickname, String username) {
        if (nickname != null && !nickname.isEmpty()) {
            return nickname;
        }
        if (username != null && !username.isEmpty()) {
            return username;
        }
        return "Guest";
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
