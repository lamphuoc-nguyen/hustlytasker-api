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
    // đầu. SALARY_COMPLETED (msg#16, "đã kiếm được") và tập "đang chờ" (msg#17 — nay là PENDING_PAY, spec v2 §4) là HAI
    // tập khác nhau: trước D2 cả hai đều trỏ về cùng Set.of(COMPLETED) nên hai aggregate query của payroll trông như trùng
    // nhau, dù ý nghĩa hoàn toàn khác. Không đổi tuỳ tiện.
    public static final Set<String> SALARY_COMPLETED = Set.of(COMPLETED);

    // P4 Giai đoạn C2 — hợp đồng RIÊNG với bảng vàng leaderboard (P4-12: chung BỘ SO SÁNH với bảng thưởng F13, không chung
    // tập). Spec v2 R10 (W1): Hoàn tất là điểm chốt DUY NHẤT — Revision (hệ cũ đếm cả nó) là việc đang sửa, không phải doanh
    // thu đã kiếm; đếm nó thì một yêu cầu sửa của khách, một cú kéo vào cột Revision làm phồng bảng vàng, và tentativeRevenue
    // (= revenue + pending) đếm Revision HAI lần vì Revision cũng là lương chờ. Giá trị nay trùng SALARY_COMPLETED nhưng vẫn
    // là hằng số riêng: ba con số (thưởng, bảng vàng, phân tích) là ba hợp đồng, đổi một cái phải là quyết định có tên.
    public static final Set<String> LEADERBOARD_REVENUE_STATUSES = Set.of(COMPLETED);

    // P4 Giai đoạn D3/D5 — hợp đồng RIÊNG với cụm màn hình phân tích (`getAnalyticsData`, `getUserPerformanceScore`).
    // Cùng quyết định R10 ở trên: "task đã hoàn tất" là Hoàn tất, không còn Revision. Không gộp với
    // LEADERBOARD_REVENUE_STATUSES — xem lý lẽ P4-12 ở trên.
    //
    // ⚠️ Ở ĐÂY tập này đếm SỐ TASK (`_count.id`), không cộng tiền — cùng tập trạng thái, khác phép đo.
    public static final Set<String> ANALYTICS_COMPLETED_STATUSES = Set.of(COMPLETED);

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

    // Spec v2 §9.6 D1 + §9.2 E2 (W2): nhóm Sản xuất CÓ người nhận — cron đánh "Quá hạn" khi qua hạn chót và nhắc 24h/1h trước
    // hạn. Thêm Nhận task / Đã nhận task (E2: hết hạn mà chưa bấm Bắt đầu; hệ cũ vốn quét cả hai, Velox từng thu hẹp còn
    // Đang thực hiện). Vẫn là hàng rào: nhóm Duyệt (Revision, A2–A7) KHÔNG BAO GIỜ bị ghi đè status — D2 chỉ gắn cờ + báo.
    public static final Set<String> OVERDUE_ELIGIBLE = Set.of(ASSIGNED, ASSIGNED_LEGACY, IN_PROGRESS);

    // Spec v2 §9.6 D2: task nhóm Duyệt đang chờ EDITOR (sửa nội bộ A3, sửa theo khách A6, Revision cũ) — quá hạn thì báo thêm
    // editor; các status còn lại của nhóm Duyệt chờ quản lý/khách nên chỉ quản lý được báo (người chậm không phải editor).
    public static final Set<String> WAITING_ON_EDITOR = Set.of(REVISION, REVIEW_A3, REVIEW_A6);

    public static boolean isValidStatus(String status) {
        return status != null && VALID.contains(status);
    }

    /**
     * Spec v2 R3' (Q5) — một status ghi vào task có buộc xoá hạn chót không: CHỈ {@code Hoàn tất}. Revision và A2–A7 GIỮ hạn
     * (thay D2 cũ và RV 2026-09-10, vốn xoá ở Revision): quá hạn của nhóm duyệt tính từ chính hạn đó (§9.6). Áp cho MỌI đường
     * ghi status — menu, kéo thả, hàng loạt, MCP, portal, cú lật của review.
     *
     * <p>Vế còn lại của R3' — {@code Đang đợi giao} không mang hạn — KHÔNG nằm ở đây: hạn bị xoá đúng lúc người nhận bị gỡ
     * (thu hồi, trả về chợ: {@code TaskRepository.casUnassign}/{@code casReturn}), vì chỉ ở đó "không còn người nhận" mới là
     * sự thật. Task tạo mới chưa giao vẫn được mang hạn (hạn của phiên chợ).
     */
    public static boolean requiresNullDeadline(String status) {
        return COMPLETED.equals(status);
    }

    /**
     * Spec v2 G4 (§6) + R3'/R4 + §4 ("Đang đợi giao: hạn chót xoá khi trả về hàng đợi, người nhận cũng bị gỡ") — QA VQ-31:
     * a move INTO "Đang đợi giao" out of work (the production or review group) is the return to the queue, whatever the
     * task's editor field says (an account deleted under it leaves "assigneeId" null — ON DELETE SET NULL — while the task
     * is still In progress with that editor's deadline). Not a return: staying in the queue (a fresh marketplace task keeps
     * the deadline it was created with) or leaving a closed status (reopening a cancelled task keeps its deadline, as the
     * restore does — §4 "Đã hủy: Giữ"). An admin's pick of the queue on a task that HAS an editor is a return whatever its
     * status — {@code TaskServiceImpl.updateTaskStatus} checks that itself.
     */
    public static boolean returnsToQueue(String from, String to) {
        return WAITING_FOR_ASSIGN.equals(to) && from != null && !WAITING_FOR_ASSIGN.equals(from)
                && (PRODUCTION_GROUP.contains(from) || REVIEW_GROUP.contains(from));
    }

    // (REVIEW_EVENT_PREDECESSORS — the RV-B "A2 ← Mux READY" guard — was removed in status automation v2 W1: the ready-cut
    // table, V1/E1/E1b/V7 with their predecessors, lives in review's TaskSyncServiceImpl, its only user.)

    // ==================================================================== Spec v2 §4 — nhóm, nhãn khách, lương chờ
    // W0 (automation trạng thái, spec v2 §3/§4/§12): MỘT bảng nhóm dùng chung thay cho việc backend set,
    // analytics stage và cột board FE mỗi nơi tự gộp status theo kiểu riêng. W0 chỉ khai báo; W1 nối lương chờ
    // (PENDING_PAY thay SALARY_PENDING) và R3' (requiresNullDeadline chỉ còn Hoàn tất); W2 nối OVERDUE_ELIGIBLE (D1/E2) và
    // REVIEW_GROUP (cờ D2, TaskDeadlines). CLIENT_FACING vẫn mang nghĩa cũ — các wave sau.

    /** Nhóm trạng thái theo cột "Nhóm" của spec v2 §4. Mỗi status trong {@link #VALID} thuộc đúng một nhóm. */
    public enum StatusGroup {
        PRODUCTION,
        INTERNAL_REVIEW,
        CLIENT_REVIEW,
        CLOSED
    }

    // Revision là "Duyệt nội bộ (cũ)" và Quá hạn là "Sản xuất (hệ thống đặt)" theo đúng bảng §4 — đừng dời
    // Quá hạn sang nhóm Duyệt: cờ quá hạn của nhóm Duyệt (D2) là cờ, KHÔNG phải status.
    private static final java.util.Map<String, StatusGroup> GROUP_BY_STATUS = java.util.Map.ofEntries(
            java.util.Map.entry(WAITING_FOR_ASSIGN, StatusGroup.PRODUCTION),
            java.util.Map.entry(ASSIGNED, StatusGroup.PRODUCTION),
            java.util.Map.entry(ASSIGNED_LEGACY, StatusGroup.PRODUCTION),
            java.util.Map.entry(IN_PROGRESS, StatusGroup.PRODUCTION),
            java.util.Map.entry(OVERDUE, StatusGroup.PRODUCTION),
            java.util.Map.entry(REVISION, StatusGroup.INTERNAL_REVIEW),
            java.util.Map.entry(REVIEW_A2, StatusGroup.INTERNAL_REVIEW),
            java.util.Map.entry(REVIEW_A3, StatusGroup.INTERNAL_REVIEW),
            java.util.Map.entry(REVIEW_A4, StatusGroup.INTERNAL_REVIEW),
            java.util.Map.entry(REVIEW_A5, StatusGroup.CLIENT_REVIEW),
            java.util.Map.entry(REVIEW_A6, StatusGroup.CLIENT_REVIEW),
            java.util.Map.entry(REVIEW_A7, StatusGroup.CLIENT_REVIEW),
            java.util.Map.entry(COMPLETED, StatusGroup.CLOSED),
            java.util.Map.entry(CANCELLED, StatusGroup.CLOSED),
            java.util.Map.entry(CANCELLED_LEGACY, StatusGroup.CLOSED)
    );

    /** Nhóm của một status; {@code null} khi status null hoặc không thuộc {@link #VALID} (vd. row 'HIDDEN', G5). */
    public static StatusGroup groupOf(String status) {
        return status == null ? null : GROUP_BY_STATUS.get(status);
    }

    // Các tập nhóm SUY RA từ GROUP_BY_STATUS, không gõ tay lần hai — thêm một status mới chỉ cần sửa một bảng.
    public static final Set<String> PRODUCTION_GROUP = statusesIn(StatusGroup.PRODUCTION);
    public static final Set<String> INTERNAL_REVIEW_GROUP = statusesIn(StatusGroup.INTERNAL_REVIEW);
    public static final Set<String> CLIENT_REVIEW_GROUP = statusesIn(StatusGroup.CLIENT_REVIEW);
    // "Nhóm Duyệt" của spec (§9.6 cờ quá hạn, §18 kéo thả) = duyệt nội bộ + khách duyệt.
    public static final Set<String> REVIEW_GROUP = statusesIn(StatusGroup.INTERNAL_REVIEW, StatusGroup.CLIENT_REVIEW);

    private static Set<String> statusesIn(StatusGroup... groups) {
        Set<StatusGroup> wanted = Set.of(groups);
        return Set.copyOf(GROUP_BY_STATUS.entrySet().stream()
                .filter(e -> wanted.contains(e.getValue()))
                .map(java.util.Map.Entry::getKey)
                .toList());
    }

    // ---- Nhãn tiếng Anh khách thấy (§4 cột "Khách thấy nhãn", §12) ----
    public static final String CLIENT_LABEL_IN_PRODUCTION = "In production";
    public static final String CLIENT_LABEL_RECEIVED = "Received";
    public static final String CLIENT_LABEL_IN_PROGRESS = "In progress";
    public static final String CLIENT_LABEL_IN_REVISION = "In revision";
    public static final String CLIENT_LABEL_READY_FOR_REVIEW = "Ready for your review";
    public static final String CLIENT_LABEL_REVISING = "Revising";
    public static final String CLIENT_LABEL_IN_REVIEW = "In review";
    public static final String CLIENT_LABEL_COMPLETED = "Completed";
    public static final String CLIENT_LABEL_CLOSED = "Closed";

    // §12: A2/A3/A4 gộp chung "In progress" — khách không được đoán ra vòng duyệt nội bộ đang ở bước nào.
    // Quá hạn cũng hiện "In progress" (§13: khách không thấy cờ/status quá hạn).
    private static final java.util.Map<String, String> CLIENT_LABEL_BY_STATUS = java.util.Map.ofEntries(
            java.util.Map.entry(WAITING_FOR_ASSIGN, CLIENT_LABEL_IN_PRODUCTION),
            java.util.Map.entry(ASSIGNED, CLIENT_LABEL_RECEIVED),
            java.util.Map.entry(ASSIGNED_LEGACY, CLIENT_LABEL_RECEIVED),
            java.util.Map.entry(IN_PROGRESS, CLIENT_LABEL_IN_PROGRESS),
            java.util.Map.entry(OVERDUE, CLIENT_LABEL_IN_PROGRESS),
            java.util.Map.entry(REVISION, CLIENT_LABEL_IN_REVISION),
            java.util.Map.entry(REVIEW_A2, CLIENT_LABEL_IN_PROGRESS),
            java.util.Map.entry(REVIEW_A3, CLIENT_LABEL_IN_PROGRESS),
            java.util.Map.entry(REVIEW_A4, CLIENT_LABEL_IN_PROGRESS),
            java.util.Map.entry(REVIEW_A5, CLIENT_LABEL_READY_FOR_REVIEW),
            java.util.Map.entry(REVIEW_A6, CLIENT_LABEL_REVISING),
            java.util.Map.entry(REVIEW_A7, CLIENT_LABEL_IN_REVIEW),
            java.util.Map.entry(COMPLETED, CLIENT_LABEL_COMPLETED),
            java.util.Map.entry(CANCELLED, CLIENT_LABEL_CLOSED),
            java.util.Map.entry(CANCELLED_LEGACY, CLIENT_LABEL_CLOSED)
    );

    /**
     * Nhãn tiếng Anh cho khách (§4/§12); {@code null} khi status không nhận diện được. Caller KHÔNG được
     * fallback về chính chuỗi status — khách không bao giờ được thấy tên status tiếng Việt nội bộ (§11/§12).
     */
    public static String clientLabel(String status) {
        return status == null ? null : CLIENT_LABEL_BY_STATUS.get(status);
    }

    /**
     * §4 cột "Lương chờ" (Q4, R10) — MỘT tập cho mọi phép tính "lương chờ": bảng lương (pending pay, theo từng tiền tệ), bảng
     * vàng (pendingRevenue) và cờ {@code pendingPay} trên task. Thay SALARY_PENDING (D2 2026-08-30, vốn tính cả Quá hạn).
     * Quá hạn và chính tả cũ "Đã nhận task" KHÔNG tính — cố ý (Q4): bài chưa được quản lý đưa lại vào luồng thì chưa là lương
     * chờ, và editor phải THẤY điều đó (cờ trên task). Hoàn tất là điểm chốt (đã thành lương, không còn "chờ"); Đã huỷ không
     * tính. Hàng đợi ghi "Có" theo bảng; các tổng theo người nhận vốn lọc {@code assigneeId IS NOT NULL} nên nó không cộng gì.
     */
    public static final Set<String> PENDING_PAY = Set.of(
            WAITING_FOR_ASSIGN,
            ASSIGNED,
            IN_PROGRESS,
            REVISION,
            REVIEW_A2,
            REVIEW_A3,
            REVIEW_A4,
            REVIEW_A5,
            REVIEW_A6,
            REVIEW_A7
    );

    /** {@code true} nếu status tính vào "lương chờ" theo spec v2 §4 — cùng tập {@link #PENDING_PAY} mà payroll cộng. */
    public static boolean pendingPay(String status) {
        return status != null && PENDING_PAY.contains(status);
    }
}
