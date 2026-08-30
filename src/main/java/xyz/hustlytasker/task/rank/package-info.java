// D1 (F13 checklist, 2026-08-30): mở NamedInterface này CÓ CHỦ ĐÍCH để module `payroll` phụ thuộc
// được vào `MonthlyRankQuery` — xem javadoc của interface đó. Trước F13, `task.rank` chứa thẳng entity
// `MonthlyRank` (stopgap A7 của F04, TODO(F13) "di dời sang module payroll") + repository của nó;
// F13 dời cả hai sang `payroll.entity`/`payroll.repository`, package này giờ CHỈ còn interface port.
//
// KHÔNG thêm entity/repository nào khác vào package này — nếu `task` cần đọc thêm dữ liệu do `payroll`
// sở hữu, thêm method vào `MonthlyRankQuery` (hoặc một port mới, named interface mới), không phải mở
// lại toàn bộ package cho `payroll` xuyên thủng.
@org.springframework.modulith.NamedInterface("rank")
package xyz.hustlytasker.task.rank;
