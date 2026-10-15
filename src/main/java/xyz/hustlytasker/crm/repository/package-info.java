// Round A2 (owner Q3, 2026-10-12): the analytics screen this interface was opened for ("Hồ sơ vi phạm", error logs) is gone
// with penalty points, and `analytics -> crm::repository` with it. The interface stays open for `payroll` (BG5 XLSX export
// reads Project names). The history below explains why it was opened at the repository level.
//
// P4 Giai đoạn E (2026-09-06) — NamedInterface ĐẦU TIÊN của module `crm`. Trước lượt này `crm` không
// mở gì cả: nó sở hữu đúng một bảng (`Project`) và không module nào cần đọc bảng đó.
//
// Vì sao mở, và vì sao mở ở TẦNG REPOSITORY chứ không tầng service: màn "Hồ sơ vi phạm" của P4
// (`getStaffErrorLogsDetail`) hiện tên dự án bên cạnh tên khách hàng cho mỗi task có lỗi. Đó là một
// lượt ĐỌC thuần tên, không phải một hành động nghiệp vụ — nên nó đi đúng khuôn `client::entity`/
// `client::repository` (đọc-only, mở từ trước cho `task`/`portal`/`finance`/`crm`), KHÔNG phải khuôn
// `client::service`/`portal::audit` (những cổng đó tồn tại vì có một đường GHI cần khoanh vùng).
// `ProjectRepository` cũng vẫn là repository DUY NHẤT của `crm`, nên mở package này không rộng hơn
// mở một interface riêng.
//
// ⚠️ Chiều cạnh là `analytics -> crm::repository`, và nó phải MỘT CHIỀU. `crm` đã phụ thuộc
// `task::entity`/`task::repository`, nên **không được** thêm `task -> crm::*` để `task` tự trả tên dự
// án hộ — đó là đường đi trông tự nhiên nhất (Task đã giữ `projectId`) và nó đóng vòng `task <-> crm`
// ngay lập tức. `analytics` đọc thẳng là cách duy nhất không tạo vòng.
//
// KHÔNG thêm method GHI vào repository này rồi để module ngoài gọi — `crm` sở hữu `Project` và giữ
// nguyên vai trò đó (nguyên tắc A1, F05). Một module ngoài cần GHI thì mở `crm::service` như `client`
// đã làm ở F14, đừng nới cổng đọc này.
@org.springframework.modulith.NamedInterface("repository")
package xyz.hustlytasker.crm.repository;
