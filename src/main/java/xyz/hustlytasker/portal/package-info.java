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
// MODULE NÀY SỞ HỮU 7 BẢNG (đều đã có sẵn trong V1__baseline.sql, chưa từng có code Java nào map trước
// khi module này lần lượt nhận chúng):
//   ClientShareLink, ClientTaskRequest, Rating, TaskComment, TaskCommentReaction,
//   TaskCommentReadState, AuditLog, ClientShareLinkUnlock
// Thêm bảng mới thì thêm vào danh sách này TRONG CÙNG LƯỢT — đó là bài học F08-11: ModulithTest kiểm
// allowedDependencies chứ KHÔNG kiểm comment, nên danh sách này là thứ người ta tra để biết bảng thuộc về
// ai, và nó đứng yên suốt F07 lẫn F08 vì không ai cập nhật.
//
// H7 (2026-09-03): ClientShareLinkUnlock là bảng MỚI (V13__client_share_link_unlock.sql) — bằng chứng một
// trình duyệt đã mở khoá một ClientShareLink có đặt mật khẩu. Cùng hình dạng ShareLinkUnlock của `review`
// nhưng là bảng RIÊNG, có chủ ý: xem cảnh báo "hai không gian token tách biệt" ngay phía trên, và javadoc
// của chính entity đó.
//
// F14 D1 (2026-08-30): Invoice/InvoiceItem (cùng InvoiceStatus) DỜI RA khỏi danh sách trên, sang module
// `finance` — module đó trở thành writer đầu tiên (portal chỉ từng đọc, F09). `portal` vẫn đọc hai bảng
// này y hệt trước, nhưng qua NamedInterface mới `portal.invoice` (package con của chính portal — xem
// package-info ở đó) mà `finance` implement, không còn map entity trực tiếp.
//
// F11 (2026-08-28): thêm TaskCommentReadState (dấu mốc đã đọc) và AuditLog (ĐỌC-ONLY, xem javadoc entity —
// module này không bao giờ ghi vào AuditLog, chỉ merge nó vào feed bình luận). AuditLog là entity Java ĐẦU
// TIÊN của cả dự án map bảng này; mọi audit trước F11 (F01-F10) chỉ là dòng text qua logger AUTH_AUDIT,
// chưa từng có ai INSERT thật.
//
// `Client` KHÔNG thuộc module này — nó vẫn do `client` sở hữu; `portal` chỉ đọc.
//
// Chiều phụ thuộc: TẤT CẢ đều là chiều ĐỌC, trừ 9 bảng của chính nó. Không entity nào của `portal` giữ
// @ManyToOne sang module khác — khoá thô String/Integer, đúng tiền lệ `Task.workspaceId` của F05 R1.
//
// F09 E3 (2026-08-27): `review::entity`/`review::repository`/`review::storage` được thêm vào — module
// `review` đã mở ba NamedInterface đó CÙNG LƯỢT (xem `review/package-info.java`). `portal` chỉ đọc
// ReviewAsset/ReviewVersion (danh sách tài liệu tải về) và gọi R2Storage (presigned GET + zip streaming
// — xem PortalDocumentServiceImpl). msg#10 (`reviewAsset.findMany (READY) + findClientReviewSlugs` của
// B7's snapshot) và cầu nối screening (§0.1, `ensureScreeningIdentity`) VẪN CHƯA build — ranh giới mở
// rồi không có nghĩa hai việc đó tự động xong, chỉ là không còn bị chặn bởi thiếu NamedInterface nữa.
//
// F10 (2026-08-28, quyết định A1 qua AskUserQuestion): `task::service`, `task::dto-request`,
// `task::dto-response`, và `tenant::service` được thêm vào CÙNG LƯỢT với
// `ClientRequestActionsServiceImpl` — không có công nào trong 4 công này tồn tại trước F10.
// `ClientRequestActionsServiceImpl.accept(...)` gọi thẳng `TaskService.createTask(...)` (module `task`)
// thay vì tự ghi `Task` qua `taskRepository.save(...)`: `task::entity`/`task::repository` đã đủ để viết
// trực tiếp, nhưng làm vậy sẽ phải chép tay `claimSource`, `version`, `TaskStatusCatalog.statusForAssignee`,
// và dòng audit `TASK_CREATE` — đúng loại nợ trùng-lặp-guard mà `TaskAccessGuard` của F05 đã trả giá một
// lần rồi. `tenant::service` chỉ để gọi `WorkspaceAccessService.verifyAccess(ADMIN)` — cùng lời gọi F04
// `createTask` và F05 B2 `toggleMarketplace` đã dùng, KHÔNG phải nguyên tắc truy cập mới.
// F11 (2026-08-28): `user::entity`/`user::repository` được thêm vào CÙNG LƯỢT với
// `TaskCommentActionsServiceImpl` — không có công nào trong 2 công này tồn tại trước F11 (`portal` trước đó
// chỉ biết `userId` như một chuỗi thô, chưa bao giờ cần load `User` thật). Cần để: (a) resolve tên hiển thị
// của tác giả/assignee một bình luận STAFF (client-side comment của F09 không cần vì không hiện tên nhân
// viên cụ thể — xem javadoc `PortalCommentResponse`), và (b) lọc `role = CLIENT` khỏi danh sách mention
// target (msg#20, HT-026 — xem `WorkspaceMemberRepository.searchMentionableMembers`, module `tenant`, vốn
// đã import `User` sẵn từ trước F11 nên không cần allowedDependencies riêng ở phía `tenant`).
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                // VX-D30: a brand's client conversation — read and written through discussion's port.
                "discussion::api",
                "client::entity",
                "client::repository",
                "task::entity",
                "task::repository",
                "task::util",
                "task::service",
                "task::dto-request",
                "task::dto-response",
                "tenant::entity",
                "tenant::repository",
                "tenant::service",
                // F16 D7 (2026-09-02) — cạnh MỚI, và nó đi ngược khuôn `portal::audit` mà
                // `payroll`/`finance`/`crm` dùng: `tenant` KHÔNG được phụ thuộc `portal::audit` vì ba
                // dòng ngay trên đã tạo cạnh `portal -> tenant`, nên chiều ngược sẽ ĐÓNG VÒNG và
                // Modulith từ chối thẳng. Nên `tenant` khai port `TenantAuditPort` và `portal` — chủ
                // sở hữu bảng `AuditLog` — implement nó (`portal.audit.TenantAuditPortAdapter`).
                // Cạnh này cùng chiều với ba dòng trên, không vòng nào bị đóng.
                "tenant::audit",
                "user::entity",
                "user::repository",
                // P8 Giai đoạn B (2026-09-05) — cạnh MỚI, cùng khuôn `tenant::audit` ngay trên và
                // cùng lý do: hai dòng ngay trước đã tạo cạnh `portal -> user` từ F11, nên
                // `user -> portal::audit` sẽ ĐÓNG VÒNG. `user` khai port `UserAuditPort`, `portal`
                // implement (`portal.audit.UserAuditPortAdapter`). Cạnh này cùng chiều với hai
                // dòng trên, không vòng nào bị đóng.
                "user::audit",
                // AF G (2026-09-14) — cạnh MỚI, cùng khuôn `tenant::audit`/`user::audit` ngay trên và cùng lý do: `portal -> task::*`
                // (sáu dòng đầu) đã có, nên `task -> portal::audit` sẽ ĐÓNG VÒNG. `task` khai port `TaskAuditPort`, `portal`
                // implement (`portal.audit.TaskAuditPortAdapter`). Caller: PricingRule/PriceTemplate CRUD (audit `pricing_rule.*`,
                // `price_template.*` — tên action là dữ liệu bộ lọc P7, phải khớp hệ cũ).
                "task::audit",
                "notification::entity",
                "notification::repository",
                // VX-E18: a client's decision notifies staff only as the agency's notification defaults allow.
                "notification::service",
                "review::entity",
                "review::repository",
                "review::storage",
                // Velox deliverable grid (2026-09-20): signed poster + version for tasks sent to the client — see
                // review/portal/package-info.java. review never depends on portal, so no cycle.
                "review::portal",
                "auth::service",
                // F17 Giai đoạn E (2026-09-09): gate quota/feature/khoá ghi — chiều X -> billing, không vòng.
                "billing::audit",
                // F17 Giai đoạn E (2026-09-09): gate quota/feature/khoá ghi — chiều X -> billing, không vòng.
                "billing::service",
                // P8 Giai đoạn C (2026-09-05) — cạnh MỚI, port audit thứ BA (sau `tenant::audit` và
                // `user::audit` ở trên). Cùng lý do: dòng ngay trên đã tạo cạnh `portal -> auth`, nên
                // `auth -> portal::audit` sẽ ĐÓNG VÒNG. `auth` khai `AuthAuditPort`, `portal`
                // implement (`portal.audit.AuthAuditPortAdapter`).
                // ⚠️ Ba dòng `*::audit` trong danh sách này giống hệt nhau về mục đích — nếu cần cái
                // thứ TƯ, hãy nâng interface lên `common` thay vì chép tiếp. Xem javadoc AuthAuditPort.
                "auth::audit",
                // P5 (2026-09-06) — `AuditLogServiceImpl` đọc `CustomUserDetails.getImpersonatorId()`
                // từ `SecurityContextHolder` để chú thích dòng audit khi thao tác diễn ra trong phiên
                // đóng vai. Cạnh một chiều, không vòng: `auth` không import gì của `portal` (nó đi
                // qua `AuthAuditPort` ở dòng trên). Lượt P5 wire cạnh này mà không khai ở đây.
                // ⚠️ Cạnh này là một QUYẾT ĐỊNH chưa được rà: nó buộc tầng audit phải biết kiểu cụ
                // thể của Spring Security. Khuôn `*::audit` phía trên (port do bên kia khai) là lối
                // thoát có sẵn nếu muốn cắt phụ thuộc đó — chưa làm, vì P5 chưa qua vòng rà soát nào.
                "auth::security",
                "common::entity",
                "common::exception",
                "common::dto-response",
                "common::repository",
                "common::util"
        }
)
package xyz.hustlytasker.portal;
