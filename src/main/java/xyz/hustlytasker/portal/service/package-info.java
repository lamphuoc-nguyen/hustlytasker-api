// BG7 D1 (2026-09-26): mở cho module `mcp` (tool get_task_activity, sau này add_comment ở E) — chỉ GỌI service, luật quyền nằm
// trong service. Chiều mcp -> portal, không vòng (không module nào phụ thuộc `mcp`).
@org.springframework.modulith.NamedInterface("service")
package xyz.hustlytasker.portal.service;
