package xyz.hustlytasker.analytics.errorlog;

import java.time.LocalDateTime;
import java.util.List;

/**
 * P4 Giai đoạn D ({@code D2}) — port thứ HAI phía {@code analytics} vào bảng {@code ErrorLog} mà
 * {@code payroll} sở hữu (F13). Cùng khuôn và cùng chiều với {@link LeaderboardErrorLogQuery} của
 * Giai đoạn C: {@code analytics} khai interface, {@code payroll} cung cấp bean implement
 * ({@code xyz.hustlytasker.payroll.analytics.ErrorLogAnalyticsQueryAdapter}). Cạnh biên dịch duy
 * nhất vẫn là {@code payroll -> analytics::errorlog}; không có cạnh ngược, nên không đóng vòng.
 *
 * <h2>Vì sao một interface MỚI chứ không thêm method vào {@link LeaderboardErrorLogQuery}</h2>
 * Hai port phục vụ hai màn hình khác nhau với hai hợp đồng khác nhau, và cái sau có một method GHI
 * ({@link #deleteErrorLog}). Nhét một đường xoá vào một interface tên là "Leaderboard…" sẽ làm mọi
 * người đọc sau này tin rằng bảng vàng có quyền xoá dữ liệu của {@code payroll}. Package
 * {@code analytics.errorlog} (đã là {@code NamedInterface} từ Giai đoạn C) không đổi — biên giới
 * module giữ nguyên, chỉ số interface bên trong tăng, đúng lối thoát mà javadoc
 * {@code package-info} của package này đã chừa sẵn.
 *
 * <h2>⚠️ Port này là chỗ ĐẦU TIÊN có đường GHI vào {@code ErrorLog}</h2>
 * {@code ErrorLogRepository} được khai là chỉ-đọc từ F13, và javadoc của nó nói rõ rằng thêm một
 * đường ghi <i>"là một quyết định phạm vi riêng chứ không phải bổ sung âm thầm"</i>. {@code D6} của
 * P4 CHÍNH LÀ quyết định đó, và đây là chỗ nó được ghi lại. Không thêm method ghi thứ hai vào đây
 * nếu không có một mục checklist tương đương đứng sau nó.
 *
 * <h2>⚠️ LUẬT hình dạng: port này chỉ trả CỘT CỦA BẢNG {@code ErrorLog}, không trả dữ liệu đã nối</h2>
 * Đặt ra ở Giai đoạn E khi {@code getStaffErrorLogsDetail} cần {@code ErrorDictionary.code},
 * {@code User.nickname} và {@code Task.title} cho mỗi dòng lỗi. Cách sai — và là cách hệ cũ viết
 * (một {@code include} lồng bốn tầng) — là để port trả sẵn cả cụm đó. Nó sai vì hai bảng trong đó
 * {@code payroll} <b>không được phép đọc</b>: {@code ErrorDictionary} thuộc {@code analytics}, và một
 * câu JPQL nối tới nó từ {@code payroll} là cạnh module lách qua đường chuỗi ký tự — {@code ModulithTest}
 * không bắt được, vì nó soi import Java chứ không soi nội dung {@code @Query}.
 *
 * <p>Vì thế: {@link #findLogsForUser} trả {@code errorId} và {@code detectedById} <b>thô</b>, và
 * {@code analytics} tự nối sang {@code ErrorDictionary} (bảng của chính nó), {@code User},
 * {@code Task}, {@code Client}, {@code Project} bằng những cạnh nó đã khai tường minh. Port ở lại
 * đúng một việc: đọc các hàng của bảng {@code payroll} sở hữu.
 */
public interface ErrorLogAnalyticsQuery {

    /**
     * {@code D3} — tổng điểm phạt theo từng {@code userId} trong một workspace, đúng
     * {@code errorLog.groupBy({ by: ['userId'], _sum: { calculatedScore } })} của
     * {@code getAnalyticsData}.
     *
     * <p>Khác {@link LeaderboardErrorLogQuery#userIdsWithErrorLogs} ở chỗ bảng tổng hợp <b>đọc thật
     * con số</b> (cột "Tổng Lỗi"), còn bảng vàng chỉ mượn tập khoá ({@code C2b}). Cùng một câu
     * {@code GROUP BY} dưới đáy, hai hợp đồng khác nhau ở trên.
     */
    List<UserPenalty> sumPenaltyByUserId(String workspaceId);

    /**
     * {@code D2b} — tổng {@code frequency} và {@code calculatedScore} theo từng {@code errorId} cho
     * MỘT người trong MỘT workspace, đúng
     * {@code errorLog.groupBy({ by: ['errorId'], where: { userId } })} của
     * {@code getUserErrorDetails}.
     *
     * <p>⚠️ {@code workspaceId} là tham số bắt buộc, không phải tuỳ chọn: hệ cũ viết
     * {@code where: { userId }} trông như không lọc tenant, nhưng extension của
     * {@code getWorkspacePrisma} chèn thêm {@code workspaceId} vào {@code where} của mọi
     * {@code groupBy} — bộ lọc có thật, chỉ là vô hình tại chỗ gọi ({@code P4-22}). Bỏ nó ở bản port
     * là biến một câu đọc bình thường thành đường rò dữ liệu xuyên tenant.
     */
    List<ErrorPenalty> sumByErrorIdForUser(String workspaceId, String userId);

    /**
     * P4 Giai đoạn E ({@code E1}) — tổng điểm phạt của MỘT người trong MỘT workspace, đúng
     * {@code errorLog.aggregate({ _sum: { calculatedScore }, where: { userId } })} của
     * {@code getUserPerformanceScore}.
     *
     * <p>⚠️ <b>KHÔNG lọc {@code ErrorDictionary.isActive}</b> — hệ cũ cũng không. Con số này vì thế
     * đứng CÙNG PHE với cột "Tổng Lỗi" của bảng tổng hợp ({@link #sumPenaltyByUserId}) và <b>lệch</b>
     * khỏi tổng cộng tay các dòng của {@code getUserErrorDetails}, vốn chỉ duyệt mã còn hiệu lực.
     * Xem {@code P4-21}; đây là hành vi đang chạy, không phải sót.
     *
     * @return {@code 0} nếu người này chưa có dòng lỗi nào — không phải {@code null}, đúng
     *         {@code _sum.calculatedScore || 0} của hệ cũ.
     */
    long sumPenaltyForUser(String workspaceId, String userId);

    /**
     * P4 Giai đoạn E ({@code E1}) — mọi dòng {@code ErrorLog} của MỘT người trong MỘT workspace, thứ
     * tự {@code createdAt} giảm dần, cho {@code getStaffErrorLogsDetail}.
     *
     * <p>Chỉ trả cột của bảng {@code ErrorLog} — xem LUẬT hình dạng ở javadoc interface. Việc nối
     * sang từ điển lỗi, người phát hiện và task là của {@code analytics}.
     *
     * <p><b>Thứ tự có khoá phá hoà.</b> Hệ cũ chỉ có {@code orderBy: { createdAt: 'desc' }}; hai dòng
     * cùng mốc thời gian (một lượt ghi nhiều lỗi cho cùng task trong cùng mili-giây là chuyện thường)
     * sẽ đổi chỗ tuỳ lượt gọi. Thêm {@code id} làm khoá thứ hai giữ nguyên thứ tự người dùng thấy
     * (mốc thời gian vẫn là khoá chính) nhưng làm kết quả ghim được bằng test.
     */
    List<ErrorLogRow> findLogsForUser(String workspaceId, String userId);

    /**
     * {@code D6} — xoá CỨNG một hàng {@code ErrorLog}, giới hạn trong {@code workspaceId} của người
     * gọi.
     *
     * <p>⚠️ <b>Hai tham số, không phải một.</b> Hệ cũ viết {@code errorLog.delete({ where: { id } })}
     * — đọc lướt thì tưởng xoá theo id trần, và một bản port chép y hệt thành
     * {@code deleteById(errorLogId)} sẽ cho phép admin của workspace A xoá sổ ghi lỗi của workspace
     * B. Bộ lọc {@code workspaceId} có thật trong hệ cũ, do extension chèn vào (danh sách các phép
     * được chèn có cả {@code delete}) — xem {@code P4-22}.
     *
     * @return {@code true} nếu đã xoá đúng một hàng; {@code false} nếu không có hàng nào khớp CẢ
     *         {@code errorLogId} lẫn {@code workspaceId} — caller phải phân biệt được hai tình huống
     *         này để trả lỗi thay vì báo thành công suông.
     */
    boolean deleteErrorLog(String workspaceId, String errorLogId);

    /** Một dòng của {@link #sumPenaltyByUserId}. */
    record UserPenalty(String userId, long totalPenalty) {
    }

    /** Một dòng của {@link #sumByErrorIdForUser}. */
    record ErrorPenalty(String errorId, long totalFrequency, long totalPenalty) {
    }

    /**
     * Một hàng {@code ErrorLog} thô của {@link #findLogsForUser}. {@code errorId} và
     * {@code detectedById} là KHOÁ, không phải tên hiển thị — {@code analytics} tự resolve.
     */
    record ErrorLogRow(String errorLogId, String taskId, String errorId, long frequency,
                       long penalty, String detectedById, LocalDateTime createdAt) {
    }
}
