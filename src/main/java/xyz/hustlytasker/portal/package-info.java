// Portal — F09 · Client portal (`/share/{token}`). Cổng dành cho KHÁCH HÀNG, phân biệt rõ với `/r/{slug}`
// của F08: F08 là một `ShareLink` gắn với MỘT review asset và người xem là khách vãng lai ẩn danh; F09 là
// một `ClientShareLink` gắn với TOÀN BỘ một `Client` — mọi Task, Invoice và review asset của khách đó, trải
// trên bao nhiêu Workspace tuỳ ý.
//
// ⚠️ HAI KHÔNG GIAN TOKEN TÁCH BIỆT, KHÔNG ĐƯỢC LẪN. Token của `ClientShareLink` KHÔNG được thoả
// `resolveGuestForWrite` của F08, và ngược lại. Cầu nối hợp pháp DUY NHẤT giữa hai bên là
// `ensureScreeningIdentity` (F09 §0.1) — và nó phải là một service do module `review` sở hữu rồi `portal`
// gọi sang, chứ không phải `portal` tự ghi vào bảng của `review` (giữ đúng nguyên tắc A1 của F05: chỉ module
// sở hữu mới được GHI vào bảng của nó).
//
// VÌ SAO LÀ MODULE RIÊNG, KHÔNG PHẢI NUÔI LỚN `client` (quyết định A9, 2026-08-27):
// `task` đã khai `client::repository` trong allowedDependencies của nó (`TaskServiceImpl` validate
// `Task.clientId`). Cho `client` phụ thuộc ngược lại vào `task` sẽ ĐÓNG MỘT VÒNG, mà Spring Modulith từ chối
// thẳng bất kể cấu hình NamedInterface — đúng thất bại mà PROJECT_STATE ghi lại lúc `user` bị chuyển sang
// CLOSED. `client` vì vậy ở nguyên vai trò module entity dùng chung, mỏng.
//
// MODULE NÀY SỞ HỮU 7 BẢNG (đều đã có sẵn trong V1__baseline.sql, chưa từng có code Java nào map):
//   ClientShareLink, ClientTaskRequest, Rating, TaskComment, TaskCommentReaction, Invoice, InvoiceItem
// Thêm bảng mới thì thêm vào danh sách này TRONG CÙNG LƯỢT — đó là bài học F08-11: ModulithTest kiểm
// allowedDependencies chứ KHÔNG kiểm comment, nên danh sách này là thứ người ta tra để biết bảng thuộc về
// ai, và nó đứng yên suốt F07 lẫn F08 vì không ai cập nhật.
//
// `Client` KHÔNG thuộc module này — nó vẫn do `client` sở hữu; `portal` chỉ đọc.
//
// Chiều phụ thuộc: TẤT CẢ đều là chiều ĐỌC, trừ 7 bảng của chính nó. Không entity nào của `portal` giữ
// @ManyToOne sang module khác — khoá thô String/Integer, đúng tiền lệ `Task.workspaceId` của F05 R1.
//
// F09 E3 (2026-08-27): `review::entity`/`review::repository`/`review::storage` được thêm vào — module
// `review` đã mở ba NamedInterface đó CÙNG LƯỢT (xem `review/package-info.java`). `portal` chỉ đọc
// ReviewAsset/ReviewVersion (danh sách tài liệu tải về) và gọi R2Storage (presigned GET + zip streaming
// — xem PortalDocumentServiceImpl). msg#10 (`reviewAsset.findMany (READY) + findClientReviewSlugs` của
// B7's snapshot) và cầu nối screening (§0.1, `ensureScreeningIdentity`) VẪN CHƯA build — ranh giới mở
// rồi không có nghĩa hai việc đó tự động xong, chỉ là không còn bị chặn bởi thiếu NamedInterface nữa.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "client::entity",
                "client::repository",
                "task::entity",
                "task::repository",
                "task::util",
                "tenant::entity",
                "tenant::repository",
                "notification::entity",
                "notification::repository",
                "review::entity",
                "review::repository",
                "review::storage",
                "auth::service",
                "common::entity",
                "common::exception",
                "common::dto-response",
                "common::repository",
                "common::util"
        }
)
package xyz.hustlytasker.portal;
