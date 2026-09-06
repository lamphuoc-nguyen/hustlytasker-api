package xyz.hustlytasker.analytics.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.analytics.entity.ErrorDictionary;

import java.util.List;

/**
 * P4 Giai đoạn D ({@code D1}) — từ điển mã lỗi, CHỈ ĐỌC.
 *
 * <h2>⚠️ ĐỌC TRƯỚC KHI THÊM METHOD — bảng này KHÔNG có trục tenant nào cả</h2>
 * Không {@code workspaceId}, không {@code profileId}, và khác {@link UserPresenceRepository} thì ở
 * đây cũng <b>không có JOIN nào suy ra được tenant</b>: từ điển là dữ liệu CHUNG cho mọi tenant,
 * đúng như hệ cũ khai báo tường minh ({@code prisma-workspace.ts} xếp {@code ErrorDictionary} vào
 * cả {@code bypassModels} lẫn {@code noProfileModels} — {@code P4-20}).
 *
 * <p>Vì thế {@code WorkspaceScopedRepositoryTest} không soi file này, và <b>đúng như vậy</b> — khác
 * hẳn {@code UserPresence}/{@code TaskTag} ({@code P4-4}/{@code P8-6}) nơi việc không bị soi là một
 * LỖ. Ở đây không có gì để rò: mọi hàng đều là dữ liệu chung. Cái phải canh là chiều ngược lại —
 * <b>không được ghi</b> vào bảng dùng chung này từ một đường có ngữ cảnh workspace, vì một tenant sẽ
 * sửa từ điển của mọi tenant còn lại. Repository này do đó không có method ghi nào, cùng kỷ luật
 * {@code ErrorLogRepository} (F13): muốn ghi thật thì đó là một quyết định phạm vi riêng, không phải
 * bổ sung âm thầm.
 */
@Repository
public interface ErrorDictionaryRepository extends JpaRepository<ErrorDictionary, String> {

    /**
     * {@code D2b} — toàn bộ mã lỗi còn hiệu lực, đúng {@code errorDictionary.findMany({ where: {
     * isActive: true } })} của hệ cũ.
     *
     * <p>⚠️ Bộ lọc {@code isActive} này là nguồn của một khoảng lệch CÓ THẬT giữa hai màn hình —
     * {@code P4-21}: bảng tổng hợp cộng điểm phạt trên MỌI {@code ErrorLog}, còn bản chi tiết theo
     * người chỉ duyệt qua các mã CÒN hiệu lực, nên một lỗi thuộc mã đã tắt vẫn nằm trong tổng nhưng
     * biến mất khỏi phần chi tiết. Port nguyên trạng (§1.1); đọc finding trước khi "sửa cho khớp".
     */
    List<ErrorDictionary> findByIsActiveTrue();
}
