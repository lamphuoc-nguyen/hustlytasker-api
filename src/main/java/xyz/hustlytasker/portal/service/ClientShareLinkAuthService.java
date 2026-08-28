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
     * @param recordAccess msg#2 {@code recordAccess=true} — chỉ trang chính đếm lượt truy cập; các action
     *                     về sau resolve lại token nhưng KHÔNG được bơm thêm {@code accessCount}.
     */
    ShareLinkScope resolveShareToken(String rawToken, boolean recordAccess, String ipAddress);
}
