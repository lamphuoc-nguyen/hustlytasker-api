package xyz.hustlytasker.crm.dto.response;

import java.util.List;

/**
 * P6 Giai đoạn B, mục {@code B2c} (2026-09-04) — kết quả một lượt khôi phục subtree.
 *
 * <h2>Vì sao endpoint này thôi trả {@code Void}</h2>
 * Khôi phục cả subtree ({@code Q-P6-2}) làm lộ ra {@code P6-11}: hai client cùng tên, cùng {@code parentId},
 * cùng nằm trong thùng rác là trạng thái <b>tạo được bằng endpoint công khai</b> (guard trùng tên của
 * {@code createClient} chỉ soi sibling {@code ACTIVE}, nên "tạo Acme → xoá → tạo Acme → xoá" là hợp lệ ở
 * từng bước). Khôi phục cây cha khi đó sẽ đưa cả hai lên {@code ACTIVE} cùng lúc, và bảng {@code Client}
 * <b>không có unique index nào trên tên</b> để đỡ.
 *
 * <p>Bản đầu của Giai đoạn B chặn cả lượt bằng {@code CRM_CLIENT_DUPLICATE_NAME}. Dữ liệu không hỏng,
 * nhưng cây đó <b>không khôi phục được nữa và người dùng không có đường tự gỡ</b> — không có endpoint đổi
 * tên ({@code updateClient} chưa có chữ ký, {@code H14}), còn {@code permanentlyDeleteClient} thì bị
 * {@code D6} chặn khi node còn con.
 *
 * <p>Chủ dự án chốt 2026-09-04: <b>khôi phục phần làm được, trả về phần bị bỏ</b>. Đây là lựa chọn duy nhất
 * trong bốn lựa chọn có <b>tiền lệ ngay trong chính diagram P6</b> — msg#21 của lane Review trả
 * {@code restored[] movedToRoot}, đúng hình dạng "đây là thứ tôi khôi phục được, và đây là thứ đã không về
 * đúng chỗ bạn tưởng". Nó cũng là lựa chọn duy nhất vừa <b>không siết</b> thứ người dùng đang làm được
 * (§1.1), vừa gỡ được dữ liệu Neon cũ có thể đã kẹt sẵn.
 *
 * <h2>Hai luật của phép bỏ qua</h2>
 * <ol>
 *   <li><b>Không chọn hộ ai thắng.</b> Hai node trong thùng rác trùng tên cùng cấp thì <b>cả hai</b> bị bỏ,
 *       không phải "giữ cái id nhỏ hơn". Chọn một là phát minh một quy tắc nghiệp vụ không ai yêu cầu.</li>
 *   <li><b>Bỏ một node thì bỏ cả cây con của nó.</b> Khôi phục một node mà cha nó ở lại thùng rác tạo ra
 *       đúng trạng thái {@code CRM_CLIENT_PARENT_NOT_ACTIVE} sinh ra để ngăn.</li>
 * </ol>
 *
 * <p>⚠️ <b>Node GỐC bị chặn thì vẫn NÉM</b>, không trả về danh sách rỗng: đó là hành vi đã ship từ F15 D9
 * cho một ca vốn đã đúng (người dùng bấm khôi phục một client mà tên đang bị chiếm ⇒ một lỗi rõ ràng vẫn
 * hữu ích hơn một {@code 200} không khôi phục được gì). Phép bỏ qua chỉ áp cho <b>hậu duệ</b>.
 *
 * @param restoredIds id đã thật sự chuyển sang {@code ACTIVE}, thứ tự BFS (gốc trước)
 * @param skipped     hậu duệ bị bỏ lại trong thùng rác, kèm lý do máy đọc được
 */
public record RestoreClientResponse(
        List<Integer> restoredIds,
        List<SkippedClient> skipped
) {

    /**
     * @param reason <b>mã máy đọc, KHÔNG phải chữ hiển thị.</b> Frontend tự chọn câu tiếng Việt — dựng một
     *               câu mới ở đây là phát minh chữ mà người dùng đọc, thứ §1.1 bắt phải hỏi trước.
     */
    public record SkippedClient(Integer id, String name, SkipReason reason) {
    }

    public enum SkipReason {
        /** Trùng tên với một client {@code ACTIVE} đang sống ở cùng cấp. */
        DUPLICATE_NAME_WITH_ACTIVE,
        /** Trùng tên với một node KHÁC cũng đang trong thùng rác, cùng cấp — cả hai cùng bị bỏ. */
        DUPLICATE_NAME_WITHIN_TRASH,
        /** Bản thân nó không va chạm gì, nhưng cha nó đã bị bỏ nên nó không có chỗ để về. */
        PARENT_SKIPPED
    }
}
