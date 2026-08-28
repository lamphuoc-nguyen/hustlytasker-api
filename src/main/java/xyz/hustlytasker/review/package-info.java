// Review — F06 upload (R2 + Mux) + F07 team review & status + F08 guest /r/. Khai tường minh
// allowedDependencies theo đúng bài học F04-13, thay vì để Spring Modulith suy ngầm từ import — một
// import mới lén vào module khác sẽ làm ModulithTest đỏ, đó là mục đích.
//
// Module này SỞ HỮU 13 bảng. Nguyên tắc A1 của F05 vẫn áp: chỉ module sở hữu mới được GHI vào bảng
// của nó — nên DANH SÁCH NÀY LÀ THỨ NGƯỜI TA TRA để biết một bảng thuộc về ai. Thiếu một dòng ở đây
// biến quy tắc sở hữu thành phỏng đoán, và ModulithTest KHÔNG bắt được (nó kiểm allowedDependencies,
// không kiểm comment) — đó là F08-11 của vòng review 5: danh sách đứng yên ở 5 bảng của F06 suốt cả
// F07 lẫn F08. Thêm bảng mới thì thêm vào đây trong cùng lượt.
//   F06: ReviewFolder, ReviewAsset, ReviewVersion, UploadSession, WebhookEvent
//   F07: ShareLink, ShareLinkItem, ReviewComment, ReviewActivity
//   F08: GuestSession, GuestEmailVerification, GuestSubscription, ShareLinkUnlock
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
                "task::repository",
                "task::util",
                "notification::entity",
                "notification::repository",
                "auth::service",
                "common::entity",
                "common::exception",
                "common::dto-response",
                "common::repository",
                // F08 B3/B4: IpUtil cho rate-limit theo IP (identity) — cùng khuôn auth module dùng.
                "common::util"
        }
)
package xyz.hustlytasker.review;
