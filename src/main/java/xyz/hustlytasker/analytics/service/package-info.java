// BG7 D1 (2026-09-26): mở cho module `mcp` (tool get_my_performance / get_leaderboard) — chỉ GỌI service, luật quyền + gate
// ANALYTICS nằm trong service. Chiều mcp -> analytics, không vòng (không module nào phụ thuộc `mcp`).
@org.springframework.modulith.NamedInterface("service")
package xyz.hustlytasker.analytics.service;
