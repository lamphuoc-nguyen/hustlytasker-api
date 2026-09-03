package xyz.hustlytasker.portal.service;

/**
 * F09 Giai đoạn B · cổng của client portal. Tương đương {@code GuestShareGateService} bên F08, nhưng cho
 * một không gian token hoàn toàn khác — xem {@code portal/package-info.java}.
 */
public interface ClientShareLinkAuthService {

    /**
     * msg#2–7 — đổi token thô lấy {@link ShareLinkScope}, hoặc ném {@code PORTAL_LINK_UNAVAILABLE}.
     *
     * <p><b>MỘT mã lỗi cho mọi thất bại</b> (msg#4-5 "uniform failure … 404 giống hệt mọi lỗi"): sai định
     * dạng, không tồn tại, đã revoke, hết hạn, client không ACTIVE hoặc đã soft-delete (A11), <b>và cả
     * vượt rate limit</b>. Danh sách đó là nguyên văn điều kiện {@code alt} của diagram. Đừng tách mã ra
     * cho "dễ debug": token chính là toàn bộ bí mật ở đây, nên mọi phân biệt đều biến endpoint thành máy
     * dò — hoặc dò token có thật, hoặc dò trạng thái khách hàng.
     *
     * <p>⚠️ <b>Rate-limit trả 404 chứ không 429, và đó là chỗ F09 lệch khỏi F08 một cách có chủ đích.</b>
     * F08 B3 trả 429 cho {@code /unlock}; diagram F09 gộp {@code rate-limited} vào đúng nhánh "uniform
     * failure" với bốn lỗi kia. Theo quy tắc §1.1, diagram thắng bản năng. Lưu ý cụm 5 (tải PDF hoá đơn,
     * msg#48) thì <b>ngược lại</b> — nó trả 429 kèm {@code Retry-After}, vì tới được đó nghĩa là đã qua
     * cổng, không còn gì để giấu nữa. Hai hành vi khác nhau trên cùng một feature là cố ý.
     *
     * <p><b>H7 (2026-09-03) — NGOẠI LỆ DUY NHẤT của luật "một mã lỗi" ở trên, và nó có chủ ý.</b> Nếu
     * link có đặt {@code passphraseHash} mà {@code unlockToken} không mở được nó, method này ném
     * {@code PORTAL_PASSPHRASE_REQUIRED} (401) chứ không phải 404. Lý do luật kia không bị vi phạm: mọi
     * kiểm định của luật đó — token có thật, chưa revoke, chưa hết hạn, client còn sống — đã chạy
     * <b>xong và đã đậu</b> trước khi tới nhánh này, nên người gọi chắc chắn đang cầm một token thật.
     * Không còn gì để giấu, và một link đòi mật khẩu mà trả 404 y hệt token bịa thì chính người CÓ mật
     * khẩu cũng không biết phải làm gì. Đây đúng là cách F08 tách {@code SHARE_PASSWORD_REQUIRED} khỏi
     * {@code SHARE_UNAVAILABLE}.
     *
     * @param recordAccess msg#2 {@code recordAccess=true} — chỉ trang chính đếm lượt truy cập; các action
     *                     về sau resolve lại token nhưng KHÔNG được bơm thêm {@code accessCount}.
     * @param unlockToken  H7 — token thô do {@link #unlock} trả về, khách gửi lại qua header
     *                     {@code X-Portal-Unlock-Token}. {@code null} là hợp lệ và là trường hợp thường
     *                     gặp nhất: link không đặt mật khẩu thì tham số này không bao giờ được đọc tới.
     *                     <b>Tham số này KHÔNG có overload thiếu nó, và đừng thêm.</b> Một overload
     *                     3-tham-số sẽ là đường để endpoint tiếp theo lặng lẽ bỏ qua cổng mật khẩu —
     *                     chính xác cái bẫy mà javadoc impl gọi là "một luật cài ở một chỗ thì không
     *                     quên được, một luật rải ở tám chỗ thì lần thứ chín sẽ quên".
     */
    ShareLinkScope resolveShareToken(String rawToken, boolean recordAccess, String ipAddress, String unlockToken);

    /**
     * H7 — đổi mật khẩu của link lấy một token mở khoá có hạn. Khuôn {@code GuestShareGateService.unlock}
     * của F08 B3, cho không gian token của F09.
     *
     * <p><b>Ném {@code PORTAL_LINK_UNAVAILABLE} (404)</b> cho mọi lỗi thuộc về chính cái link (không tồn
     * tại / revoke / hết hạn / client chết) — luật uniform của msg#4-5 vẫn nguyên vẹn ở đây vì chưa có
     * gì chứng minh người gọi cầm token thật. <b>Ném {@code PORTAL_PASSPHRASE_INCORRECT} (403)</b> chỉ
     * khi link thật, còn sống, có đặt mật khẩu, và mật khẩu gửi lên sai.
     *
     * <p>⚠️ <b>Link KHÔNG đặt mật khẩu cũng ném {@code PORTAL_PASSPHRASE_INCORRECT}</b>, không phải một
     * mã "link này không cần mật khẩu". Trả lời trung thực ở đó biến endpoint thành máy dò: bất kỳ ai
     * cầm token cũng biết được link đó có được bảo vệ hay không mà không cần đoán đúng mật khẩu nào.
     *
     * @return token mở khoá thô — chỉ tồn tại trong giá trị trả về của LẦN GỌI NÀY, DB chỉ giữ sha256.
     */
    String unlock(String rawToken, String passphrase, String ipAddress);
}
