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
        assertTrue(TaskStatusCatalog.VALID.containsAll(TaskStatusCatalog.PENDING_PAY));
        assertTrue(TaskStatusCatalog.VALID.containsAll(TaskStatusCatalog.OVERDUE_ELIGIBLE));
        assertTrue(TaskStatusCatalog.VALID.containsAll(TaskStatusCatalog.LEADERBOARD_REVENUE_STATUSES));
        assertTrue(TaskStatusCatalog.VALID.containsAll(TaskStatusCatalog.ANALYTICS_COMPLETED_STATUSES));
    }

    // Spec v2 R10 (W1-B, thay P4 C2/D5 "Hoàn tất + Revision"): Hoàn tất là điểm chốt DUY NHẤT của doanh thu/"đã hoàn tất"
    // — bảng vàng, phân tích và bảng thưởng cùng một tập giá trị. Vẫn là ba hằng số (ba hợp đồng, P4-12); test ghim rằng
    // Revision (việc đang sửa, và là lương chờ) không còn được đếm là doanh thu ở đâu cả.
    @Test
    void leaderboardAndAnalyticsCountOnlyCompleted_R10() {
        assertEquals(java.util.Set.of(TaskStatusCatalog.COMPLETED), TaskStatusCatalog.LEADERBOARD_REVENUE_STATUSES);
        assertEquals(java.util.Set.of(TaskStatusCatalog.COMPLETED), TaskStatusCatalog.ANALYTICS_COMPLETED_STATUSES);
        assertFalse(TaskStatusCatalog.LEADERBOARD_REVENUE_STATUSES.contains(TaskStatusCatalog.REVISION));
        assertFalse(TaskStatusCatalog.ANALYTICS_COMPLETED_STATUSES.contains(TaskStatusCatalog.REVISION));
        // tentativeRevenue = revenue + pendingRevenue: hai tập không giao nhau ⇒ không task nào bị cộng hai lần.
        assertTrue(java.util.Collections.disjoint(TaskStatusCatalog.LEADERBOARD_REVENUE_STATUSES, TaskStatusCatalog.PENDING_PAY));
    }

    // Spec v2 §4/Q4 (W1-B, thay F13 D2 SALARY_PENDING): lương chờ là MỘT tập — PENDING_PAY — không giao với SALARY_COMPLETED.
    // Quá hạn, Đã nhận task (chính tả cũ) và Đã huỷ không tính; hàng đợi có trong bảng nhưng các tổng theo người nhận
    // không cộng được nó (assigneeId IS NOT NULL).
    @Test
    void salaryCompletedAndPendingPayAreDisjoint_Q4() {
        assertEquals(java.util.Set.of(TaskStatusCatalog.COMPLETED), TaskStatusCatalog.SALARY_COMPLETED);
        assertEquals(10, TaskStatusCatalog.PENDING_PAY.size());
        assertTrue(java.util.Collections.disjoint(TaskStatusCatalog.SALARY_COMPLETED, TaskStatusCatalog.PENDING_PAY));
        assertFalse(TaskStatusCatalog.PENDING_PAY.contains(TaskStatusCatalog.OVERDUE), "Q4: Quá hạn KHÔNG là lương chờ");
        assertFalse(TaskStatusCatalog.PENDING_PAY.contains(TaskStatusCatalog.ASSIGNED_LEGACY));
        assertFalse(TaskStatusCatalog.PENDING_PAY.contains(TaskStatusCatalog.CANCELLED));
        assertTrue(TaskStatusCatalog.PENDING_PAY.contains(TaskStatusCatalog.REVISION));
        for (String status : TaskStatusCatalog.VALID) {
            assertEquals(TaskStatusCatalog.PENDING_PAY.contains(status), TaskStatusCatalog.pendingPay(status), status);
        }
    }

    @Test
    void terminalAndClientFacingHoldTheGuardedStatuses() {
        assertEquals(java.util.Set.of("Hoàn tất", "Đã huỷ", "Đã hủy"), TaskStatusCatalog.TERMINAL);
        // "Đã gửi video (khách)" là status khách hàng nhìn thấy — non-admin không được tự đẩy sang.
        assertTrue(TaskStatusCatalog.CLIENT_FACING.contains("Đã gửi video (khách)"));
        assertTrue(TaskStatusCatalog.CLIENT_FACING.contains(TaskStatusCatalog.COMPLETED));
    }

    @Test
    void overdueEligibleIsTheProductionGroupWithAnEditorAndNeverAReviewStatus() {
        // Spec v2 §9.6 D1 + §9.2 E2 (W2): Nhận task / Đã nhận task (hết hạn mà chưa Bắt đầu) join Đang thực hiện. Was
        // Set.of(IN_PROGRESS) — changed on purpose. Still a fence: the cron never overwrites a review-group status (D2 is a
        // flag), nor the queue (no editor), nor Quá hạn itself.
        assertEquals(java.util.Set.of(TaskStatusCatalog.ASSIGNED, TaskStatusCatalog.ASSIGNED_LEGACY,
                TaskStatusCatalog.IN_PROGRESS), TaskStatusCatalog.OVERDUE_ELIGIBLE);
        assertTrue(TaskStatusCatalog.PRODUCTION_GROUP.containsAll(TaskStatusCatalog.OVERDUE_ELIGIBLE));
        for (String review : TaskStatusCatalog.REVIEW_GROUP) {
            assertFalse(TaskStatusCatalog.OVERDUE_ELIGIBLE.contains(review), review);
        }
        assertFalse(TaskStatusCatalog.OVERDUE_ELIGIBLE.contains(TaskStatusCatalog.WAITING_FOR_ASSIGN));
        assertFalse(TaskStatusCatalog.OVERDUE_ELIGIBLE.contains(TaskStatusCatalog.OVERDUE));
    }

    @Test
    void reviewOverdueTellsTheEditorOnlyWhileTheTaskWaitsOnThem_AC24() {
        // §9.6 D2: A3, A6 and Revision wait on the editor; A2/A4/A5/A7 wait on the manager or the client.
        assertEquals(java.util.Set.of(TaskStatusCatalog.REVISION, TaskStatusCatalog.REVIEW_A3, TaskStatusCatalog.REVIEW_A6),
                TaskStatusCatalog.WAITING_ON_EDITOR);
        assertTrue(TaskStatusCatalog.REVIEW_GROUP.containsAll(TaskStatusCatalog.WAITING_ON_EDITOR));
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
    void requiresNullDeadlineIsCompletedOnly_R3prime() {
        // Spec v2 R3' (Q5, thay D2 / RV 2026-09-10): chỉ Hoàn tất xoá hạn chót — Revision giữ (AC12), như A2–A7 (AC22).
        assertTrue(TaskStatusCatalog.requiresNullDeadline(TaskStatusCatalog.COMPLETED));
        assertFalse(TaskStatusCatalog.requiresNullDeadline(TaskStatusCatalog.REVISION));
        // Hàng đợi xoá hạn ở chỗ gỡ người nhận (casUnassign/casReturn), không qua hàm này.
        assertFalse(TaskStatusCatalog.requiresNullDeadline(TaskStatusCatalog.WAITING_FOR_ASSIGN));
        assertFalse(TaskStatusCatalog.requiresNullDeadline(TaskStatusCatalog.IN_PROGRESS));
        assertFalse(TaskStatusCatalog.requiresNullDeadline(TaskStatusCatalog.CANCELLED));
        assertFalse(TaskStatusCatalog.requiresNullDeadline(null));
        for (String status : TaskStatusCatalog.REVIEW_GROUP) {
            assertFalse(TaskStatusCatalog.requiresNullDeadline(status), status);
        }
    }

    @Test
    void returnsToQueueIsAMoveIntoTheQueueOutOfWork_G4_VQ31() {
        // Out of production or review into "Đang đợi giao": the return (editor, assigner, deadline go — casUnassign).
        for (String from : java.util.List.of(TaskStatusCatalog.ASSIGNED, TaskStatusCatalog.ASSIGNED_LEGACY,
                TaskStatusCatalog.IN_PROGRESS, TaskStatusCatalog.OVERDUE)) {
            assertTrue(TaskStatusCatalog.returnsToQueue(from, TaskStatusCatalog.WAITING_FOR_ASSIGN), from);
        }
        for (String from : TaskStatusCatalog.REVIEW_GROUP) {
            assertTrue(TaskStatusCatalog.returnsToQueue(from, TaskStatusCatalog.WAITING_FOR_ASSIGN), from);
        }
        // Staying in the queue, or reopening a closed task, is not a return; nor is any other target.
        assertFalse(TaskStatusCatalog.returnsToQueue(TaskStatusCatalog.WAITING_FOR_ASSIGN, TaskStatusCatalog.WAITING_FOR_ASSIGN));
        for (String from : java.util.List.of(TaskStatusCatalog.COMPLETED, TaskStatusCatalog.CANCELLED,
                TaskStatusCatalog.CANCELLED_LEGACY)) {
            assertFalse(TaskStatusCatalog.returnsToQueue(from, TaskStatusCatalog.WAITING_FOR_ASSIGN), from);
        }
        assertFalse(TaskStatusCatalog.returnsToQueue(TaskStatusCatalog.IN_PROGRESS, TaskStatusCatalog.ASSIGNED));
        assertFalse(TaskStatusCatalog.returnsToQueue(null, TaskStatusCatalog.WAITING_FOR_ASSIGN));
        assertFalse(TaskStatusCatalog.returnsToQueue("HIDDEN", TaskStatusCatalog.WAITING_FOR_ASSIGN));
    }

    // ============================================================ Spec v2 §4 — nhóm, nhãn khách, lương chờ (W0)

    @Test
    void everyValidStatusHasExactlyOneGroup() {
        java.util.List<java.util.Set<String>> groups = java.util.List.of(
                TaskStatusCatalog.PRODUCTION_GROUP, TaskStatusCatalog.INTERNAL_REVIEW_GROUP,
                TaskStatusCatalog.CLIENT_REVIEW_GROUP);
        for (String status : TaskStatusCatalog.VALID) {
            TaskStatusCatalog.StatusGroup group = TaskStatusCatalog.groupOf(status);
            assertNotNull(group, "Status chưa có nhóm: " + status);
            long setsHolding = groups.stream().filter(s -> s.contains(status)).count();
            assertEquals(group == TaskStatusCatalog.StatusGroup.CLOSED ? 0 : 1, setsHolding,
                    "Status phải nằm trong đúng một tập nhóm: " + status);
        }
        assertNull(TaskStatusCatalog.groupOf(null));
        assertNull(TaskStatusCatalog.groupOf("HIDDEN"));
    }

    @Test
    void groupsMatchTheSpecTable() {
        assertEquals(java.util.Set.of("Đang đợi giao", "Nhận task", "Đã nhận task", "Đang thực hiện", "Quá hạn"),
                TaskStatusCatalog.PRODUCTION_GROUP);
        assertEquals(java.util.Set.of("Revision", "Đã nộp video (nội bộ)", "Đang sửa feedback (nội bộ)",
                        "Đã sửa feedback (nội bộ)"),
                TaskStatusCatalog.INTERNAL_REVIEW_GROUP);
        assertEquals(java.util.Set.of("Đã gửi video (khách)", "Đã nhận feedback (khách)", "Đã sửa feedback (khách)"),
                TaskStatusCatalog.CLIENT_REVIEW_GROUP);
        java.util.Set<String> review = new java.util.HashSet<>(TaskStatusCatalog.INTERNAL_REVIEW_GROUP);
        review.addAll(TaskStatusCatalog.CLIENT_REVIEW_GROUP);
        assertEquals(review, TaskStatusCatalog.REVIEW_GROUP);
        for (String closed : java.util.List.of("Hoàn tất", "Đã huỷ", "Đã hủy")) {
            assertEquals(TaskStatusCatalog.StatusGroup.CLOSED, TaskStatusCatalog.groupOf(closed), closed);
        }
        // Nhóm Đóng trùng khít TERMINAL hôm nay — hai khái niệm khác nhau nhưng phải cùng tập.
        for (String status : TaskStatusCatalog.VALID) {
            assertEquals(TaskStatusCatalog.TERMINAL.contains(status),
                    TaskStatusCatalog.groupOf(status) == TaskStatusCatalog.StatusGroup.CLOSED, status);
        }
    }

    @Test
    void groupSetsAreImmutable() {
        assertThrows(UnsupportedOperationException.class, () -> TaskStatusCatalog.PRODUCTION_GROUP.add("x"));
        assertThrows(UnsupportedOperationException.class, () -> TaskStatusCatalog.INTERNAL_REVIEW_GROUP.add("x"));
        assertThrows(UnsupportedOperationException.class, () -> TaskStatusCatalog.CLIENT_REVIEW_GROUP.add("x"));
        assertThrows(UnsupportedOperationException.class, () -> TaskStatusCatalog.REVIEW_GROUP.add("x"));
    }

    @Test
    void everyValidStatusHasTheSpecClientLabel() {
        java.util.Map<String, String> expected = java.util.Map.ofEntries(
                java.util.Map.entry("Đang đợi giao", "In production"),
                java.util.Map.entry("Nhận task", "Received"),
                java.util.Map.entry("Đã nhận task", "Received"),
                java.util.Map.entry("Đang thực hiện", "In progress"),
                java.util.Map.entry("Quá hạn", "In progress"),
                java.util.Map.entry("Revision", "In revision"),
                java.util.Map.entry("Đã nộp video (nội bộ)", "In progress"),
                java.util.Map.entry("Đang sửa feedback (nội bộ)", "In progress"),
                java.util.Map.entry("Đã sửa feedback (nội bộ)", "In progress"),
                java.util.Map.entry("Đã gửi video (khách)", "Ready for your review"),
                java.util.Map.entry("Đã nhận feedback (khách)", "Revising"),
                java.util.Map.entry("Đã sửa feedback (khách)", "In review"),
                java.util.Map.entry("Hoàn tất", "Completed"),
                java.util.Map.entry("Đã huỷ", "Closed"),
                java.util.Map.entry("Đã hủy", "Closed"));
        assertEquals(TaskStatusCatalog.VALID, expected.keySet(), "bảng nhãn phải phủ đúng VALID");
        expected.forEach((status, label) -> assertEquals(label, TaskStatusCatalog.clientLabel(status), status));
    }

    @Test
    void clientLabelNeverLeaksAnInternalStatus() {
        // §12: khách không bao giờ thấy chuỗi status tiếng Việt — nhãn không trùng status nào, và status lạ trả null.
        for (String status : TaskStatusCatalog.VALID) {
            assertFalse(TaskStatusCatalog.VALID.contains(TaskStatusCatalog.clientLabel(status)), status);
        }
        assertNull(TaskStatusCatalog.clientLabel(null));
        assertNull(TaskStatusCatalog.clientLabel("HIDDEN"));
    }

    @Test
    void pendingPayFollowsTheSpecColumn() {
        // §4 cột "Lương chờ" (Q4): Quá hạn KHÔNG tính; Hoàn tất là điểm chốt (đã thành lương, không còn chờ).
        java.util.Set<String> pending = java.util.Set.of("Đang đợi giao", "Nhận task", "Đang thực hiện", "Revision",
                "Đã nộp video (nội bộ)", "Đang sửa feedback (nội bộ)", "Đã sửa feedback (nội bộ)",
                "Đã gửi video (khách)", "Đã nhận feedback (khách)", "Đã sửa feedback (khách)");
        for (String status : TaskStatusCatalog.VALID) {
            assertEquals(pending.contains(status), TaskStatusCatalog.pendingPay(status), status);
        }
        assertFalse(TaskStatusCatalog.pendingPay(TaskStatusCatalog.OVERDUE));
        assertFalse(TaskStatusCatalog.pendingPay(TaskStatusCatalog.ASSIGNED_LEGACY));
        assertFalse(TaskStatusCatalog.pendingPay(TaskStatusCatalog.COMPLETED));
        assertFalse(TaskStatusCatalog.pendingPay(null));
        assertFalse(TaskStatusCatalog.pendingPay("HIDDEN"));
    }
    // (submittedPredecessorsAreExactlyTheFourEdgesIntoA2 went with REVIEW_EVENT_PREDECESSORS in status automation v2 W1 —
    // the ready-cut table is pinned by review's TaskSyncServiceImplAutomationTest.)
}
