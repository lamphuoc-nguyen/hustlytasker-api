// P4 Giai đoạn C — mở NamedInterface này CÓ CHỦ ĐÍCH để module `payroll` phụ thuộc được vào
// `LeaderboardErrorLogQuery` — xem javadoc của interface đó. Đây là CHIỀU NGƯỢC của pattern
// `task.rank`/`MonthlyRankQuery` (F13 D1): ở đó `task` khai interface cho `payroll` implement; ở đây
// `analytics` khai interface cho `payroll` implement, vì bảng thật (`ErrorLog`) do `payroll` sở hữu
// nhưng module ĐỌC nó (`analytics`) mới là bên cần port để tránh cạnh `analytics -> payroll`.
//
// KHÔNG thêm entity/repository nào khác vào package này — nếu `analytics` cần đọc thêm dữ liệu do
// `payroll` sở hữu, thêm method vào `LeaderboardErrorLogQuery` (hoặc một port mới, named interface
// mới), không phải mở lại toàn bộ package `analytics` cho `payroll` xuyên thủng.
//
// P4 Giai đoạn D (`D2`) đã đi lối thoát đó và chọn **một interface mới trong CÙNG package này**, chứ
// không một named interface thứ hai: `ErrorLogAnalyticsQuery`. Lý lẽ, để lượt sau xử cùng cách:
//   - Cạnh module KHÔNG đổi — `payroll` vốn đã phụ thuộc `analytics::errorlog`, thêm interface thứ
//     hai vào đây không mở thêm gì cho `payroll` mà nó chưa có.
//   - Nhưng KHÔNG nhét vào `LeaderboardErrorLogQuery`: interface đó mang tên một màn hình, và port
//     mới có một method GHI (`deleteErrorLog`, `D6`). Một đường xoá nằm trong interface tên
//     "Leaderboard…" sẽ dạy người đọc sau rằng bảng vàng xoá được dữ liệu của `payroll`.
// LUẬT rút ra: **một interface cho mỗi hợp đồng** (mỗi cụm màn hình), tất cả sống trong package này.
// Một named interface THỨ HAI chỉ cần khi có module thứ ba muốn đúng một phần của cái này — chưa có.
@org.springframework.modulith.NamedInterface("errorlog")
package xyz.hustlytasker.analytics.errorlog;
