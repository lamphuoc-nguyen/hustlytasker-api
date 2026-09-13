// Integration — P2 · tích hợp cloud (Google Drive / Dropbox / Frame.io) + quét thư mục.
//
// Danh sách dưới đây là ĐÚNG những gì module này import. Lượt P2 đầu tiên khai `{"common",
// "tenant", "user"}`: ba mục thô (không named interface) trong khi phần còn lại của repo khai theo
// `module::interface`, và **thiếu hai cạnh có dùng thật** — `auth::security`
// (`CustomUserDetails`, cả hai controller) và `task::dto-request` + `task::service`
// (`ScanFolderServiceImpl` gọi `TaskService.createTaskBatch`). `ModulithTest` không nói ra được
// điều này cho tới 2026-09-07 vì nó chết trước ở lỗi `common::config` của `availability`.
//
// `user` bị bỏ khỏi danh sách: không file nào của module import `xyz.hustlytasker.user.*`.
// `IntegrationToken.userId` là một `String`, không phải một cạnh.
//
// Cạnh `task::service` đi đúng chiều đã có (integration → task); chiều ngược không tồn tại.
@org.springframework.modulith.ApplicationModule(
    allowedDependencies = {
        "common::entity",
        "common::exception",
        "tenant::entity",
        "tenant::service",
        "auth::security",
        // Thêm 2026-09-08 cùng lượt vá Giai đoạn C: `RateLimitService.isCloudScanAllowed` (trần
        // 10 lượt/60s). Cùng cạnh mà `task` và `analytics` đã khai cho chính lớp đó.
        "auth::service",
        "task::dto-request",
        "task::service",
        // AF A2.3 (2026-09-13): khoá ghi theo gói trên beginConnect/callback — cần Workspace.profileId (tenant::repository)
        // và EntitlementsService (billing::service). deleteIntegration/revoke cố ý để mở: đó là giải phóng, không phải ghi mới.
        "tenant::repository",
        "billing::service"
    }
)
package xyz.hustlytasker.integration;
