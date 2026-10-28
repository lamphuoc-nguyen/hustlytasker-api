// F04-13: khai báo tường minh theo đúng checklist §1.3, thay vì để Modulith suy ngầm từ import.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "tenant::entity",
                "tenant::repository",
                "tenant::service",
                "tenant::dto-response",
                "tenant::event",
                // Video review R2 (SPEC.md §3.2): the scope resolver (task::scope) reads each person's effective access — the
                // read side only (EffectiveAccessService and its value types); tenant never depends on task.
                "tenant::access",
                "notification::entity",
                "notification::repository",
                // F12 Giai đoạn C: NotificationEmailGate + NotificationActionsService. Cạnh này đi
                // đúng chiều đã có (task → notification) nên không đóng vòng nào; chiều ngược
                // (notification → task) vẫn không tồn tại và không được thêm.
                "notification::service",
                "user::entity",
                "user::repository",
                // P1 Giai đoạn E: `assignTask`/`createTask`/`createTaskBatch` hỏi lịch rảnh/bận trước
                // khi giao việc (TaskServiceImpl:118/416/560) qua `AvailabilityCheckerService` — một
                // interface một-method do `availability` sở hữu. Lượt P1 đầu tiên wire cạnh này mà
                // KHÔNG khai ở đây; `ModulithTest` chỉ nói ra được sau khi lỗi `common::config` của
                // `availability` được sửa, vì nó chết trước ở đó.
                //
                // Vì sao KHÔNG đảo cổng theo khuôn `MonthlyRankQuery` (F13 D1: `task` khai interface,
                // `payroll` implement): khuôn đó tồn tại để tránh ĐÓNG VÒNG, vì `payroll` vốn đã phụ
                // thuộc `task`. Ở đây `availability` không import gì của `task` và không có lý do để
                // làm thế, nên `task → availability` là cạnh một chiều, không vòng. Đảo cổng ở đây
                // chỉ thêm một lớp gián tiếp mà không mua được gì.
                // ⚠️ Ngày `availability` cần đọc `Task`, cạnh này thành vòng — lúc đó mới đảo cổng.
                "availability::service",
                "auth::service",
                // F17 Giai đoạn E (2026-09-09): gate quota/feature/khoá ghi — chiều X -> billing, không vòng.
                "billing::service",
                "client::repository",
                // AF F6 (2026-09-14): VeloxHelperServiceImpl đọc tên client cho ghi chú kế thừa. Cùng chiều task -> client đã có (không
                // vòng); `client` mở sẵn NamedInterface `entity`.
                "client::entity",
                "common::entity",
                "common::exception",
                "common::dto-response",
                "common::repository",
                // Task Pricing (V63): exchange rates to VND for the client's billing currency.
                "common::fx",
                // OC D11 (2026-09-22): port audit chung thay `task::audit` (AF G) — `portal` implement một lần (common/audit).
                "common::audit",
                // Status automation v2 W2 (2026-10-04): ScheduledJobLock for the deadline sweeps (one instance per run).
                "common::scheduling"
        }
)
package xyz.hustlytasker.task;
