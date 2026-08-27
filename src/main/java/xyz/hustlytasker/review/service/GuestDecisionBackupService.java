package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.event.GuestDecisionRecordedEvent;

/**
 * F08 C10 — bốn "step" của {@code ReviewShareDecisionFn} (Inngest) trong cụm 4 của sequence
 * (msg#61-65), dựng lại trên sự kiện bền của Modulith.
 *
 * <p><b>Đây là BẢN SAO LƯU, không phải đường chính</b> (quyết định A14, người dùng chốt 2026-08-26).
 * Đường đồng bộ của C6/C7 đã chạy và đã commit TRƯỚC khi listener này được gọi; nhiệm vụ duy nhất
 * của nó là nhặt lại trường hợp đường kia thất bại một phần (thua CAS, DB chớp tắt, app chết giữa
 * chừng). Hệ quả trực tiếp: <b>gần như MỌI lần chạy bình thường của service này phải là no-op</b> —
 * nếu nó thường xuyên thay đổi được thứ gì, đó là dấu hiệu đường đồng bộ đang hỏng, không phải dấu
 * hiệu backup đang làm tốt.
 *
 * <p><b>Không gửi thông báo.</b> Cụm 4 không có bước notify nào, và đó là điều đúng: listener chạy
 * lại được vì mọi bước của nó là ghi trạng thái bất biến (idempotent), còn một thông báo gửi hai lần
 * thì không có cách nào rút lại.
 */
public interface GuestDecisionBackupService {

    /**
     * @return có thay đổi gì không. {@code false} là kết quả MONG ĐỢI ở đường chạy bình thường
     *         (đường đồng bộ đã làm hết việc, hoặc quyết định đã bị vượt qua — msg#62).
     */
    boolean replay(GuestDecisionRecordedEvent event);
}
