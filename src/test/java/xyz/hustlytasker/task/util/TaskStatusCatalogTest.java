package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * G4 + A2: cùng vai trò với {@code RoleOrderTest} của ProfileRole/WorkspaceRole — khoá lại đúng tập
 * giá trị status mà DB đang chứa. `Task.status` là `text` tự do, không có enum nào bắt lỗi giúp:
 * gõ sai 1 ký tự trong hằng số là guard bảo mật gắn với hằng số đó im lặng ngừng hoạt động.
 */
class TaskStatusCatalogTest {

    @Test
    void validContainsExactlyTheFifteenKnownStatuses() {
        // 15 = 7 status lõi F04 + 1 legacy (ASSIGNED_LEGACY) + 6 status Review + 1 legacy (
        // CANCELLED_LEGACY, phát hiện #2 2026-08-25: DB prod có 1 row "Đã hủy" — chính tả kiểu cũ,
        // khác "Đã huỷ" mà catalog và mọi code path GHI đang dùng). Xem F07 checklist §2.
        assertEquals(15, TaskStatusCatalog.VALID.size(),
                "VALID phải đúng 15 giá trị: 7 status lõi F04 + 2 legacy + 6 status Review");
        assertTrue(TaskStatusCatalog.VALID.containsAll(java.util.List.of(
                "Đang đợi giao", "Nhận task", "Đang thực hiện", "Revision", "Quá hạn", "Hoàn tất",
                "Đã huỷ", "Đã nhận task", "Đã hủy",
                "Đã nộp video (nội bộ)", "Đang sửa feedback (nội bộ)", "Đã sửa feedback (nội bộ)",
                "Đã gửi video (khách)", "Đã nhận feedback (khách)", "Đã sửa feedback (khách)")));
    }

    @Test
    void cancelledLegacySpellingIsRecognizedByCancelledAnyButNotByEqualsCancelled() {
        // Phát hiện #2 (2026-08-25): "Đã huỷ" (U+1EF7, dấu trên y) và "Đã hủy" (U+1EE7, dấu trên u)
        // là HAI CHUỖI KHÁC NHAU trông y hệt nhau. Trước khi vá, guard nào dùng .equals(CANCELLED)
        // đơn lẻ đều bỏ lọt row mang chính tả cũ — CANCELLED_ANY là chỗ duy nhất được dùng để ĐỌC.
        assertNotEquals(TaskStatusCatalog.CANCELLED, TaskStatusCatalog.CANCELLED_LEGACY);
        assertTrue(TaskStatusCatalog.CANCELLED_ANY.contains(TaskStatusCatalog.CANCELLED));
        assertTrue(TaskStatusCatalog.CANCELLED_ANY.contains(TaskStatusCatalog.CANCELLED_LEGACY));
        assertTrue(TaskStatusCatalog.TERMINAL.contains(TaskStatusCatalog.CANCELLED_LEGACY),
                "Task mang chính tả cũ vẫn phải được coi là terminal, không thì guard H3 bỏ lọt nó");
    }

    @Test
    void reviewStatusesCarryNoDiagramNodePrefix() {
        // Regression: bản đầu ghi "A2 Đã nộp video (nội bộ)"/"A3"/"A4"/"A5 Đã gửi video (khách)"/"A6"/"A7".
        // "A2".."A7" là SỐ HIỆU node trong state diagram, không thuộc chuỗi status thật — sequence
        // diagram viết thẳng `status = Đã gửi video (khách)`. Sai tiền tố ⇒ CLIENT_FACING khoá trên
        // chuỗi không row nào mang ⇒ guard "chỉ admin được set status client-facing" biến mất.
        for (String status : TaskStatusCatalog.VALID) {
            assertFalse(status.matches("^A[2-7]\b.*"),
                    "Status không được mang tiền tố số hiệu node của diagram: " + status);
        }
    }

    @Test
    void legacyAssignedStatusStaysReadable() {
        // Phát hiện #1: "Đã nhận task" không có transition đi vào, không code path nào tạo mới — nhưng
        // row cũ trong DB vẫn mang nó. Bỏ khỏi VALID là mọi row đó thành không đọc nổi.
        assertTrue(TaskStatusCatalog.isValidStatus(TaskStatusCatalog.ASSIGNED_LEGACY));
        assertNotEquals(TaskStatusCatalog.ASSIGNED, TaskStatusCatalog.ASSIGNED_LEGACY,
                "\"Nhận task\" và \"Đã nhận task\" là 2 status khác nhau, không được gộp");
    }

    @Test
    void subsetsStayInsideValid() {
        assertTrue(TaskStatusCatalog.VALID.containsAll(TaskStatusCatalog.TERMINAL));
        assertTrue(TaskStatusCatalog.VALID.containsAll(TaskStatusCatalog.CLIENT_FACING));
        assertTrue(TaskStatusCatalog.VALID.containsAll(TaskStatusCatalog.SALARY_COMPLETED));
        assertTrue(TaskStatusCatalog.VALID.containsAll(TaskStatusCatalog.SALARY_PENDING));
        assertTrue(TaskStatusCatalog.VALID.containsAll(TaskStatusCatalog.OVERDUE_ELIGIBLE));
        assertTrue(TaskStatusCatalog.VALID.containsAll(TaskStatusCatalog.LEADERBOARD_REVENUE_STATUSES));
        assertTrue(TaskStatusCatalog.VALID.containsAll(TaskStatusCatalog.ANALYTICS_COMPLETED_STATUSES));
    }

    // P4 C2 (`P4-12`) + P4 D5: bảng vàng và cụm màn hình phân tích tính trên HAI status
    // (`Hoàn tất` + `Revision`), còn bảng thưởng F13 chỉ tính `Hoàn tất`. Mượn SALARY_COMPLETED cho
    // một trong hai tập kia sẽ âm thầm làm rơi doanh thu/số task của mọi task đang ở Revision.
    //
    // Hai tập của P4 hôm nay BẰNG NHAU, và test này ghim đúng điều đó — không phải để ép chúng
    // mãi mãi bằng nhau, mà để ngày ai đó tách một trong hai thì buộc phải đọc lại chú thích ở
    // TaskStatusCatalog trước khi sửa dòng này, thay vì phát hiện ra qua một con số lệch trên UI.
    @Test
    void leaderboardAndAnalyticsCountRevisionButSalaryDoesNot() {
        assertEquals(java.util.Set.of(TaskStatusCatalog.COMPLETED, TaskStatusCatalog.REVISION),
                TaskStatusCatalog.LEADERBOARD_REVENUE_STATUSES);
        assertEquals(TaskStatusCatalog.LEADERBOARD_REVENUE_STATUSES,
                TaskStatusCatalog.ANALYTICS_COMPLETED_STATUSES);
        assertFalse(TaskStatusCatalog.SALARY_COMPLETED.contains(TaskStatusCatalog.REVISION),
                "Bảng thưởng KHÔNG tính Revision — đó là khác biệt P4-12 tồn tại để bảo vệ");
    }

    // F13 D2 (2026-08-30): SALARY_COMPLETED và SALARY_PENDING phải là hai tập KHÔNG GIAO NHAU — trước
    // D2 cả hai cùng trỏ Set.of(COMPLETED), nên phép giao rỗng là bằng chứng cụ thể chúng đã tách thật,
    // không chỉ đổi tên. 10 phần tử đúng bằng con số D2 tái dựng (VALID 15, trừ 3 terminal, trừ
    // WAITING_FOR_ASSIGN, trừ ASSIGNED_LEGACY).
    @Test
    void salaryCompletedAndSalaryPendingAreDisjoint() {
        assertEquals(java.util.Set.of(TaskStatusCatalog.COMPLETED), TaskStatusCatalog.SALARY_COMPLETED);
        assertEquals(10, TaskStatusCatalog.SALARY_PENDING.size());
        assertTrue(java.util.Collections.disjoint(TaskStatusCatalog.SALARY_COMPLETED, TaskStatusCatalog.SALARY_PENDING));
        assertFalse(TaskStatusCatalog.SALARY_PENDING.contains(TaskStatusCatalog.WAITING_FOR_ASSIGN),
                "Chưa có assignee thì không ai để nợ lương");
        assertFalse(TaskStatusCatalog.SALARY_PENDING.contains(TaskStatusCatalog.ASSIGNED_LEGACY),
                "statusForAssignee không bao giờ trả về chính tả cũ này");
    }

    @Test
    void terminalAndClientFacingHoldTheGuardedStatuses() {
        assertEquals(java.util.Set.of("Hoàn tất", "Đã huỷ", "Đã hủy"), TaskStatusCatalog.TERMINAL);
        // "Đã gửi video (khách)" là status khách hàng nhìn thấy — non-admin không được tự đẩy sang.
        assertTrue(TaskStatusCatalog.CLIENT_FACING.contains("Đã gửi video (khách)"));
        assertTrue(TaskStatusCatalog.CLIENT_FACING.contains(TaskStatusCatalog.COMPLETED));
    }

    @Test
    void overdueEligibleExcludesReviewStatuses() {
        // E5: whitelist là hàng rào an toàn — cron của module task không được đè status do Review
        // module (F06/F07/F08) sở hữu.
        assertEquals(java.util.Set.of(TaskStatusCatalog.IN_PROGRESS), TaskStatusCatalog.OVERDUE_ELIGIBLE);
        assertFalse(TaskStatusCatalog.OVERDUE_ELIGIBLE.contains(TaskStatusCatalog.REVIEW_A2));
        assertFalse(TaskStatusCatalog.OVERDUE_ELIGIBLE.contains(TaskStatusCatalog.REVISION));
    }

    @Test
    void isValidStatusRejectsNullAndUnknown() {
        assertFalse(TaskStatusCatalog.isValidStatus(null));
        assertFalse(TaskStatusCatalog.isValidStatus(""));
        assertFalse(TaskStatusCatalog.isValidStatus("A3"));
        assertFalse(TaskStatusCatalog.isValidStatus("đang thực hiện"), "so sánh status phải phân biệt hoa thường");
        assertTrue(TaskStatusCatalog.isValidStatus(TaskStatusCatalog.IN_PROGRESS));
    }

    @Test
    void statusForAssigneeHoldsTheC4Invariant() {
        // C4: có assignee ⇒ "Nhận task"; không assignee ⇒ "Đang đợi giao". Một luật, một chỗ — B1, B2,
        // C1, C2 và D1 đều gọi hàm này thay vì tự viết if/else.
        assertEquals(TaskStatusCatalog.ASSIGNED, TaskStatusCatalog.statusForAssignee("editor-1"));
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, TaskStatusCatalog.statusForAssignee(null));
    }

    @Test
    void statusForAssigneeNeverProducesTheLegacyValue() {
        // "Đã nhận task" đọc được nhưng không được sinh mới — xem Phát hiện #1.
        assertNotEquals(TaskStatusCatalog.ASSIGNED_LEGACY, TaskStatusCatalog.statusForAssignee("editor-1"));
        assertNotEquals(TaskStatusCatalog.ASSIGNED_LEGACY, TaskStatusCatalog.statusForAssignee(null));
    }

    @Test
    void assignmentCoupledIsExactlyTheThreeAssigneeBoundStatuses() {
        assertEquals(
                java.util.Set.of(TaskStatusCatalog.WAITING_FOR_ASSIGN, TaskStatusCatalog.ASSIGNED, TaskStatusCatalog.ASSIGNED_LEGACY),
                TaskStatusCatalog.ASSIGNMENT_COUPLED);
        // Không giao nhau với TERMINAL/CLIENT_FACING — nếu có thì việc D1 derive sau guard sẽ đổi nghĩa
        // của chính guard đó, và thứ tự 2 bước ấy sẽ thành business logic ngầm.
        for (String status : TaskStatusCatalog.ASSIGNMENT_COUPLED) {
            assertFalse(TaskStatusCatalog.TERMINAL.contains(status));
            assertFalse(TaskStatusCatalog.CLIENT_FACING.contains(status));
        }
    }

    @Test
    void requiresNullDeadlineCoversRevisionAndCompletedOnly() {
        // D2: quên null hoá deadline ở 2 status này là cron E5 đánh "Quá hạn" cho task đã nộp/đã xong.
        assertTrue(TaskStatusCatalog.requiresNullDeadline(TaskStatusCatalog.REVISION));
        assertTrue(TaskStatusCatalog.requiresNullDeadline(TaskStatusCatalog.COMPLETED));
        assertFalse(TaskStatusCatalog.requiresNullDeadline(TaskStatusCatalog.IN_PROGRESS));
        assertFalse(TaskStatusCatalog.requiresNullDeadline(TaskStatusCatalog.CANCELLED));
        assertFalse(TaskStatusCatalog.requiresNullDeadline(null));
        // RV (2026-09-10): các status Review giữ deadline — chủ dự án chốt giữ F04 D2.
        assertFalse(TaskStatusCatalog.requiresNullDeadline(TaskStatusCatalog.REVIEW_A2));
        assertFalse(TaskStatusCatalog.requiresNullDeadline(TaskStatusCatalog.REVIEW_A5));
    }

    @Test
    void submittedPredecessorsAreExactlyTheFourEdgesIntoA2() {
        // RV Giai đoạn B: bốn cạnh vào A2 của state diagram F07. Thêm/bớt một cạnh là đổi luồng — đổi cùng diagram.
        assertEquals(java.util.Map.of(TaskStatusCatalog.REVIEW_A2, java.util.Set.of(
                        TaskStatusCatalog.IN_PROGRESS, TaskStatusCatalog.REVISION,
                        TaskStatusCatalog.REVIEW_A4, TaskStatusCatalog.REVIEW_A5)),
                TaskStatusCatalog.REVIEW_EVENT_PREDECESSORS);
    }
}
