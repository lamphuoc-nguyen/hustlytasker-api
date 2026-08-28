// F10 (2026-08-28, A1): trước F10 không module nào ngoài `task` cần gọi thẳng `TaskService`, nên gói
// này chưa từng cần một NamedInterface. `portal` là caller đầu tiên (`ClientRequestActionsServiceImpl`
// gọi `TaskService.createTask` khi accept một `ClientTaskRequest`) — thêm NamedInterface "service" ở
// đây, cùng lượt với dòng "task::service" mới trong `portal/package-info.java`.
@org.springframework.modulith.NamedInterface("service")
package xyz.hustlytasker.task.service;
