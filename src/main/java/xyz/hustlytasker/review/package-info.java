// Review — F06 upload (R2 + Mux) + F07 team review & status + F08 guest /r/. Khai tường minh
// allowedDependencies theo đúng bài học F04-13, thay vì để Spring Modulith suy ngầm từ import — một
// import mới lén vào module khác sẽ làm ModulithTest đỏ, đó là mục đích.
//
// Module này SỞ HỮU 13 bảng. Nguyên tắc A1 của F05 vẫn áp: chỉ module sở hữu mới được GHI vào bảng
// của nó — nên DANH SÁCH NÀY LÀ THỨ NGƯỜI TA TRA để biết một bảng thuộc về ai. Thiếu một dòng ở đây
// biến quy tắc sở hữu thành phỏng đoán, và ModulithTest KHÔNG bắt được (nó kiểm allowedDependencies,
// không kiểm comment) — đó là F08-11 của vòng review 5: danh sách đứng yên ở 5 bảng của F06 suốt cả
// F07 lẫn F08. Thêm bảng mới thì thêm vào đây trong cùng lượt.
//   F06: ReviewFolder, ReviewAsset, ReviewVersion, UploadSession, ~~WebhookEvent~~
//        (F17 D5, 2026-09-09: WebhookEvent + WebhookEventRepository DỜI sang module `webhook` — bảng này
//        đã đa-provider từ F16 D8 và giờ có provider thứ hai là `paddle`; `review` chỉ còn là MỘT caller)
//   F07: ShareLink, ShareLinkItem, ReviewComment, ReviewActivity
//   F08: GuestSession, GuestEmailVerification, GuestSubscription, ShareLinkUnlock
//   UX core-flow B2 (V101, 2026-10-21): TaskClientNote — the client's portal "Request changes" notes per version. The
//        portal writes it ONLY through this module's port `review.portal.ClientNoteRecorder` (rule A1 above).
//
// Hai chiều phụ thuộc mới so với F01-F05:
//   review -> task  : đọc Task để guard "chỉ assignee mới được bàn giao" (C2, sequence #10), và đọc
//                     TaskStatusCatalog để biết chuỗi status nào là "đã duyệt" (A6).
//   review -> tenant: WorkspaceAccessService.verifyAccess cho mọi endpoint (IDOR-generic).
// Cả hai đều là chiều ĐỌC. Không entity nào của review giữ @ManyToOne sang module khác — khoá thô
// String, đúng tiền lệ Task.workspaceId của F05 R1.
//
// F09 E3 (2026-08-27): module này giờ CÓ expose NamedInterface — `entity`, `repository`, `storage`
// (xem package-info riêng của từng gói). Trước đó module hoàn toàn đóng kín, và đó chính là lý do F09
// B7/E3 phải hoãn (msg#10, tài liệu tải về). Mở đúng ba gói này, không hơn: `portal` chỉ cần đọc
// ReviewAsset/ReviewVersion và gọi R2Storage, không cần comment/activity/share-link của review.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "tenant::entity",
                "tenant::repository",
                "tenant::service",
                "task::entity",
                "task::resource",
                "task::repository",
                "task::util",
                // Status automation v2 W5-A (2026-10-04): review's Confirm fix done / T3 / confirm Hoàn tất publish the task-level
                // events of those moments (TaskFixConfirmedEvent, TaskCompletedEvent) — the same ones the task module's own paths
                // publish, so the client messages listen to one event per moment. review → task already exists: no cycle.
                "task::event",
                // Status automation v2 W7 (2026-10-08): the player's status history (GET /review/assets/{id}/status-history)
                // returns the task's §14 rows for that cut through TaskStatusHistoryService, in the task endpoint's own
                // TaskStatusHistoryResponse shape — one mapper, one guard, one naming rule. Read-only; review → task already
                // exists and task depends on nothing in review: no cycle.
                "task::service",
                "task::dto-response",
                // Status automation v2 W5-D (2026-10-07): the §11 client messages (ready for review, feedback received, approval
                // recorded, revised, completed) go out through the client channels — ClientMessenger + the contact directory
                // (declared in clientchannel, answered by crm). clientchannel depends on nothing in review: no cycle.
                "clientchannel::api",
                // Velox client review (2026-09-20): the /r/ header names the task's project (client/campaign). Read-only;
                // `client` depends on nothing in `review`, so no cycle.
                "client::entity",
                "client::repository",
                "notification::entity",
                "notification::repository",
                // Status automation v2 §9.2 (2026-10-03): E1/E1b tell the manager "Editor X đã nộp bản vN…" — the uploader's
                // name. Read-only; `user` depends on nothing in `review`, so no cycle.
                "user::entity",
                "user::repository",
                // RV Giai đoạn C (2026-09-10): NotificationEmailGate cho thư "task hoàn tất" của confirm-complete — chép
                // đúng nhánh Hoàn tất của TaskServiceImpl. Cùng cạnh `task` đã mở từ F12 Giai đoạn C.
                "notification::service",
                "auth::service",
                // F17 Giai đoạn E (2026-09-09): gate quota/feature/khoá ghi — chiều X -> billing, không vòng.
                "billing::service",
                // AF C2 (2026-09-13, N45 (2)): MediaService.renderPreview — preview ảnh dùng CHUNG semaphore ImageMagick với avatar/logo
                // (RAM là một). `media` chỉ phụ thuộc `common::exception` nên cạnh này không đóng vòng nào.
                "media::service",
                // F17 D5 (2026-09-09): sổ cái webhook nay thuộc module `webhook`; `review` đọc/ghi qua hai
                // NamedInterface này y hệt trước, chỉ đổi package import.
                "webhook::entity",
                "webhook::repository",
                "common::entity",
                "common::exception",
                "common::dto-response",
                "common::repository",
                // F08 B3/B4: IpUtil cho rate-limit theo IP (identity) — cùng khuôn auth module dùng.
                "common::util",
                // OC E1 (Q-OC-17 = a): ScheduledJobLock cho purge, CommentAttachmentJanitor và năm cron của ReviewUploadJanitor.
                "common::scheduling"
        }
)
package xyz.hustlytasker.review;
