package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * F08 D2/D3 — kết quả của verify-pin và unsubscribe.
 *
 * <p>{@code status} là một trong {@code VERIFIED} / {@code UNSUBSCRIBED} / {@code NONE}. {@code NONE}
 * nghĩa là mã đúng nhưng không có đăng ký chờ nào để đóng dấu (khách xác minh xong rồi lại bấm lần
 * nữa) — vẫn 200, vì trạng thái cuối đúng như khách mong muốn.
 */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GuestSubscriptionResponse {
    private String status;
    /** Số dòng vừa đổi trạng thái. 0 là hợp lệ và có nghĩa "không có gì để làm", không phải lỗi. */
    private int affected;
    private String message;
}
