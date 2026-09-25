// BG7 (OC F2, Q-OC-21, 2026-09-25) — máy chủ MCP cho AI + token cá nhân gắn (user, profile).
//
// Module lá: chỉ GỌI service của module sở hữu dữ liệu (luật vai trò, khoá ghi, CAS, che tiền nằm ở đó),
// không module nào phụ thuộc ngược vào `mcp`. Kế hoạch + quyết định: BG7_MCP_SERVER_CHECKLIST.md.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "tenant::entity",
                "tenant::repository",
                "tenant::service",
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
