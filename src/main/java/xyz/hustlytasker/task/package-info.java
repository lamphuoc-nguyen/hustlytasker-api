// F04-13: khai báo tường minh theo đúng checklist §1.3, thay vì để Modulith suy ngầm từ import.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "tenant::entity",
                "tenant::repository",
                "tenant::service",
                "tenant::event",
                "notification::entity",
                "notification::repository",
                // F12 Giai đoạn C: NotificationEmailGate + NotificationActionsService. Cạnh này đi
                // đúng chiều đã có (task → notification) nên không đóng vòng nào; chiều ngược
                // (notification → task) vẫn không tồn tại và không được thêm.
                "notification::service",
                "user::entity",
                "user::repository",
                "auth::service",
                "client::repository",
                "common::entity",
                "common::exception",
                "common::dto-response",
                "common::repository"
        }
)
package xyz.hustlytasker.task;
