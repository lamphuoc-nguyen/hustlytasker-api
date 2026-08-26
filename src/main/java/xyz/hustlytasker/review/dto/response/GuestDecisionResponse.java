package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.review.entity.ReviewState;

/**
 * Trả về của {@code POST …/decision} — msg#59 ({@code 200 reviewState + message}).
 *
 * <p>{@code changed=false} là nhánh no-op của msg#46 (bấm lại đúng quyết định đang có): vẫn 200, vẫn
 * lưu ghi chú, nhưng KHÔNG có cú lật nào và KHÔNG có dòng {@code ReviewActivity} nào được ghi. Trường
 * này tồn tại để client phân biệt được hai kết quả 200 đó mà không phải suy đoán từ {@code reviewState}
 * — cả hai trường hợp đều trả về cùng một giá trị trạng thái.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GuestDecisionResponse {

    private String versionId;

    private ReviewState reviewState;

    private boolean changed;

    /** Bản này có phải bản mới nhất của asset không — quyết định có lan sang Task hay không (msg#44). */
    private boolean head;

    private String message;
}
