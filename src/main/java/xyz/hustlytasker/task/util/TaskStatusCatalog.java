package xyz.hustlytasker.task.util;

import java.util.Set;

/**
 * A2: `Task.status` là `text` tự do trong DB, KHÔNG phải enum — mọi so sánh/validate status phải đi
 * qua các hằng số và tập hợp ở đây, cấm string literal rải rác trong service (cùng vai trò
 * `RoleOrderTest` với `ProfileRole`/`WorkspaceRole`). Pin lại bằng `TaskStatusCatalogTest`.
 */
public final class TaskStatusCatalog {

    private TaskStatusCatalog() {
    }

    // ---- Status lõi F04 + 1 giá trị legacy ----
    public static final String WAITING_FOR_ASSIGN = "Đang đợi giao";
    public static final String ASSIGNED = "Nhận task";
    public static final String IN_PROGRESS = "Đang thực hiện";
    public static final String REVISION = "Revision";
    public static final String OVERDUE = "Quá hạn";
    public static final String COMPLETED = "Hoàn tất";
    public static final String CANCELLED = "Đã huỷ";
    // Phát hiện #1 (checklist §2): node `DaNhanTask` không có transition đi vào — rác dữ liệu legacy,
    // không code path nào tạo ra nữa nhưng row cũ vẫn phải ĐỌC được. Không xoá khỏi VALID.
    public static final String ASSIGNED_LEGACY = "Đã nhận task";
    // Phát hiện #2 (2026-08-25, đối chiếu `SELECT DISTINCT status FROM "Task"` trên DB PROD thật
    // trước khi F07 bắt đầu ghi status Review — TODO(F06) đã yêu cầu đúng việc này): "Đã huỷ" và
    // "Đã hủy" KHÔNG PHẢI CÙNG MỘT CHUỖI. Khác biệt là chính tả kiểu cũ/kiểu mới của tiếng Việt (vị
    // trí dấu hỏi: "hu[ỷ]" U+1EF7 đặt trên y, so với "h[ủ]y" U+1EE7 đặt trên u) — hai chuỗi trông y
    // hệt nhau khi đọc mắt thường, và cùng một font. `CANCELLED` ở trên là kiểu MỚI ("huỷ"), đúng
    // chính tả mọi test và mọi code path GHI trong repo này đang dùng — nhưng DB prod có ĐÚNG 1 row
    // (di sản từ hệ Next.js cũ) mang kiểu CŨ ("hủy"), và trước phát hiện này nó vô hình với MỌI guard
    // dùng `CANCELLED`/`TERMINAL`: không lọt vào `getCancelledTasks` (WHERE status = 'Đã huỷ' không
    // khớp), và guard chặn sửa task terminal ở dòng ~556 cũng bỏ lọt nó. Cùng bài học với
    // `ASSIGNED_LEGACY` một dòng trên: dữ liệu cũ phải ĐỌC được dù không code path nào GHI nó nữa.
    public static final String CANCELLED_LEGACY = "Đã hủy";

    // V7 (2026-08-25) đã chuẩn hoá đúng 1 row từng mang chính tả này về CANCELLED, và khoá cột
    // status bằng CHECK constraint (NOT VALID vì có 1 row 'HIDDEN' chưa ai xác nhận — xem migration)
    // để chính tả cũ này không thể bị ghi thêm lần nào nữa. Giữ lại hằng số này KHÔNG phải vì DB còn
    // chứa nó, mà phòng trường hợp một đợt import dữ liệu cũ trong tương lai lại mang theo chính tả
    // này — CANCELLED_ANY vẫn phải nhận diện được nó nếu điều đó xảy ra.


    // ---- 6 status của Review module (F06/F07/F08) — ngoài phạm vi F04 nhưng dùng chung cột status ----
    // Giá trị lấy từ chính diagram (`diagram-explorer.html`): nhãn "… — A2"/"… — A5" trong state
    // diagram là SỐ HIỆU của node, KHÔNG thuộc chuỗi status. Sequence diagram viết thẳng
    // `status = Đã gửi video (khách)` và `delegateFlip(taskId, Đã gửi video (khách), version)` — tức
    // chuỗi thật không có tiền tố "A5 ". Bản trước ghi "A2 Đã nộp video (nội bộ)"/"A3"/"A4"/"A6"/"A7"
    // là sai cả 6: `CLIENT_FACING` khi đó khoá trên một chuỗi không row nào mang, nên guard "chỉ admin
    // được đẩy sang status client-facing" (H3 + HT-016) coi như không tồn tại cho status đó.
    // Việc đối chiếu `SELECT DISTINCT status FROM "Task"` trên DB thật mà chỗ này từng ghi TODO(F06)
    // ĐÃ CHẠY 2026-08-25, trước khi F07 bắt đầu ghi status Review; kết quả nằm trong V7 (nó tìm ra
    // đúng 1 row chính tả cũ — xem CANCELLED_LEGACY ở trên) nên đừng chạy lại. Phần CÒN nợ của lượt
    // đó không phải query nữa mà là 1 row 'HIDDEN' chưa ai giải thích, khiến CHECK của V7 vẫn
    // NOT VALID — OPEN_ITEMS G5. KHÔNG được tự thêm 'HIDDEN' vào VALID để chữa.
    public static final String REVIEW_A2 = "Đã nộp video (nội bộ)";
    public static final String REVIEW_A3 = "Đang sửa feedback (nội bộ)";
    public static final String REVIEW_A4 = "Đã sửa feedback (nội bộ)";
    public static final String REVIEW_A5 = "Đã gửi video (khách)";
    public static final String REVIEW_A6 = "Đã nhận feedback (khách)";
    public static final String REVIEW_A7 = "Đã sửa feedback (khách)";

    // 15 giá trị: 7 status lõi F04 + 2 legacy (ASSIGNED_LEGACY, CANCELLED_LEGACY) + 6 status Review.
    public static final Set<String> VALID = Set.of(
            WAITING_FOR_ASSIGN,
            ASSIGNED,
            IN_PROGRESS,
            REVISION,
            OVERDUE,
            COMPLETED,
            CANCELLED,
            ASSIGNED_LEGACY,
            CANCELLED_LEGACY,
            REVIEW_A2,
            REVIEW_A3,
            REVIEW_A4,
            REVIEW_A5,
            REVIEW_A6,
            REVIEW_A7
    );

    // Trạng thái kết thúc vòng đời — non-admin không được đẩy task vào, và cũng không được đẩy task RA
    // (guard terminal H3, D1 bước 3 + E4 reopen).
    // CANCELLED_LEGACY phải có mặt ở đây — nếu không, task cũ mang chuỗi kiểu cũ được coi là KHÔNG
    // terminal, và guard "non-admin không được sửa task terminal" (H3) sẽ không chặn nó.
    public static final Set<String> TERMINAL = Set.of(COMPLETED, CANCELLED, CANCELLED_LEGACY);

    /** Cả hai chính tả đều là "đã huỷ" — dùng khi cần LỌC/ĐỌC, không dùng để so sánh bằng {@code ==}/{@code .equals}. */
    public static final Set<String> CANCELLED_ANY = Set.of(CANCELLED, CANCELLED_LEGACY);

    // Status khách hàng nhìn thấy — chỉ admin được set (D1 bước 3, message #37).
    public static final Set<String> CLIENT_FACING = Set.of(COMPLETED, REVIEW_A5);

    // Hợp đồng với F13 · Payroll (E1) — D2 (2026-08-30, AskUserQuestion), thay cho Set.of(COMPLETED) ban
    // đầu. SALARY_COMPLETED (msg#16, "đã kiếm được") và SALARY_PENDING (msg#17, "đang chờ") là HAI tập
    // khác nhau lần đầu tiên: trước D2 cả hai đều trỏ về cùng Set.of(COMPLETED) nên hai aggregate query
    // của payroll trông như trùng nhau, dù ý nghĩa hoàn toàn khác. Không đổi tuỳ tiện — đổi CÙNG D2.
    public static final Set<String> SALARY_COMPLETED = Set.of(COMPLETED);

    // P4 Giai đoạn C2 — hợp đồng RIÊNG với bảng vàng leaderboard, KHÔNG dùng chung SALARY_COMPLETED.
    // `P4-12` (rà soát 2026-09-05): leaderboard và `calculateMonthlyBonus` (F13) chỉ chung BỘ SO SÁNH
    // (doanh thu ↓ → số task ↓ → tên ↑), KHÔNG chung TẬP TRẠNG THÁI — bảng vàng hệ cũ tính doanh thu
    // trên CẢ HAI status {@code COMPLETED} và {@code REVISION}, còn bảng thưởng chỉ tính
    // {@code COMPLETED}. Mượn {@code SALARY_COMPLETED} ở đây sẽ âm thầm làm rơi mất doanh thu của mọi
    // task đang ở {@code REVISION} khỏi bảng vàng.
    public static final Set<String> LEADERBOARD_REVENUE_STATUSES = Set.of(COMPLETED, REVISION);

    // P4 Giai đoạn D3/D5 — hợp đồng RIÊNG với cụm màn hình phân tích (`getAnalyticsData` và, ở Giai
    // đoạn E, `getUserPerformanceScore`). Giá trị hôm nay TRÙNG KHÍT LEADERBOARD_REVENUE_STATUSES một
    // dòng trên, và đó KHÔNG phải lý do để gộp: hệ cũ viết `['Hoàn tất', 'Revision']` ở BA chỗ rời
    // nhau (Leaderboard.tsx, getAnalyticsData, getUserPerformanceScore) — ba hợp đồng độc lập tình cờ
    // đồng ý với nhau, không phải một hằng số dùng chung. Đây đúng hình dạng cặp SALARY_COMPLETED /
    // LEADERBOARD_REVENUE_STATUSES: gộp lại thì ngày ai đó đổi tập trạng thái tính doanh thu của bảng
    // vàng, bảng phân tích sẽ đổi theo mà không một dòng nào nói ra, và đó chính là `P4-12` lặp lại.
    //
    // ⚠️ Ở ĐÂY tập này đếm SỐ TASK (`_count.id`), không cộng tiền — cùng tập trạng thái, khác phép đo.
    public static final Set<String> ANALYTICS_COMPLETED_STATUSES = Set.of(COMPLETED, REVISION);

    // D2's "mười trạng thái tái dựng": VALID (15) trừ 3 trạng thái kết thúc (COMPLETED/CANCELLED/
    // CANCELLED_LEGACY), trừ WAITING_FOR_ASSIGN (chưa có assignee, không ai để nợ lương), trừ
    // ASSIGNED_LEGACY (chính tả chết, statusForAssignee không bao giờ trả về) — còn lại đúng 10 trạng
    // thái nghĩa là "đã giao việc, chưa xong". Xem F13_PAYROLL_CHECKLIST.md §1 D2 cho lý lẽ đầy đủ.
    public static final Set<String> SALARY_PENDING = Set.of(
            ASSIGNED,
            IN_PROGRESS,
            REVISION,
            OVERDUE,
            REVIEW_A2,
            REVIEW_A3,
            REVIEW_A4,
            REVIEW_A5,
            REVIEW_A6,
            REVIEW_A7
    );

    // C4: 3 status mà ý nghĩa của chúng bị RÀNG BUỘC với việc task có assignee hay không — không được
    // set trực tiếp từ request, luôn phải suy ra bằng statusForAssignee(). Mọi status khác thì caller
    // tự chọn đích thật sự và D1 để nguyên.
    public static final Set<String> ASSIGNMENT_COUPLED = Set.of(WAITING_FOR_ASSIGN, ASSIGNED, ASSIGNED_LEGACY);

    /**
     * C4 — bất biến status ↔ assigneeId, một luật ở một chỗ. Có assignee ⇒ {@code Nhận task};
     * không assignee ⇒ {@code Đang đợi giao}. B1 (tạo), B2 (batch), C1 (giao), C2 (thu hồi), D1 (đổi
     * status) và E3 (khôi phục) đều phải đi qua đây thay vì tự viết lại if/else — đúng 6 path mà bảng
     * rule × path (G2) liệt kê cho dòng đầu tiên.
     *
     * <p>Lưu ý {@link #ASSIGNED_LEGACY}: task cũ mang giá trị đó vẫn đọc được bình thường (nó nằm
     * trong {@link #VALID}), nhưng hàm này không bao giờ TRẢ VỀ nó — không sinh thêm row legacy mới.
     */
    public static String statusForAssignee(String assigneeId) {
        return assigneeId != null ? ASSIGNED : WAITING_FOR_ASSIGN;
    }

    // E5: whitelist hàng rào an toàn cho cron — chỉ status trong tập này mới bị đánh "Quá hạn", để cron
    // của module task không ghi đè trạng thái do Review module (F06/F07/F08) sở hữu.
    public static final Set<String> OVERDUE_ELIGIBLE = Set.of(IN_PROGRESS);

    public static boolean isValidStatus(String status) {
        return status != null && VALID.contains(status);
    }

    // D2: vào Revision (#48) và Hoàn tất (#56) đều phải null hoá deadline — nếu không, cron E5 quét
    // theo deadline sẽ đánh "Quá hạn" cho cả task đã nộp/đã xong.
    // RV (2026-09-10): chủ dự án chốt GIỮ đúng hai status này — các status Review A2–A7 giữ deadline.
    public static boolean requiresNullDeadline(String status) {
        return COMPLETED.equals(status) || REVISION.equals(status);
    }

    /**
     * RV Giai đoạn B — guard tiền nhiệm cho các cú lật Task do SỰ KIỆN review gây ra (không có người bấm).
     *
     * <p>Chỉ khai cạnh mà một sự kiện hệ thống thật sự đi: <b>A2 ← Mux READY</b>. Bốn tiền nhiệm là bốn cạnh
     * vào A2 của state diagram F07 — {@code Đang thực hiện} ("F7 Mux READY"), {@code Revision} ("nộp lại bản
     * sửa"), {@code A4} ("re-upload trong vòng nội bộ"), {@code A5} ("revokeClientExposureOnNewVersion").
     * Các cạnh do người bấm (F8/F9/F10) có guard riêng trong service của chúng; đừng dồn vào đây.
     *
     * <p>Không có trong bảng ⇒ không guard tiền nhiệm (vẫn chịu guard terminal/archived của caller).
     */
    public static final java.util.Map<String, Set<String>> REVIEW_EVENT_PREDECESSORS = java.util.Map.of(
            REVIEW_A2, Set.of(IN_PROGRESS, REVISION, REVIEW_A4, REVIEW_A5)
    );
}
