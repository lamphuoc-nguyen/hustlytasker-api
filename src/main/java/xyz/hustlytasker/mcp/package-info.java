// BG7 (OC F2, Q-OC-21, 2026-09-25) — máy chủ MCP cho AI + token cá nhân gắn (user, profile).
//
// Module lá: chỉ GỌI service của module sở hữu dữ liệu (luật vai trò, khoá ghi, CAS, che tiền nằm ở đó),
// không module nào phụ thuộc ngược vào `mcp`. Kế hoạch + quyết định: BG7_MCP_SERVER_CHECKLIST.md.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "tenant::entity",
                "tenant::repository",
                "tenant::service",
                // BG7 D (2026-09-26): tool đọc — list_members gộp WorkspaceMemberResponse + ProfileMemberResponse.
                "tenant::dto-response",
                // BG7 D: tool task chỉ GỌI service (che tiền, CAS, khoá ghi ở đó); repository chỉ để McpScope đọc profileId (D-BG7-6).
                "task::service",
                // BG7 E: tool ghi dựng DTO request của app (CreateTaskRequest, UpdateTaskStatusRequest, Bulk*…) rồi gọi service.
                "task::dto-request",
                "task::dto-response",
                "task::repository",
                "task::entity",
                "task::util",
                // Payroll period round A (2026-10-12): list_payroll_periods reads periods through the task.rank port
                // (PayrollPeriodQuery) — the read-only window task already exposes on payroll's data; mcp -> payroll never.
                "task::rank",
                // BG7 D: get_task_activity — TaskCommentActionsService (NamedInterface mới portal::service).
                "portal::service",
                // BG7 D: get_my_performance / get_leaderboard (NamedInterface mới analytics::service).
                "analytics::service",
                "auth::service",
                "auth::security",
                "user::entity",
                "user::repository",
                "billing::service",
                "common::exception",
                "common::dto-response",
                "common::audit"
        }
)
package xyz.hustlytasker.mcp;
