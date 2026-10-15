// D1 (F13 checklist, 2026-08-30): mở NamedInterface này CÓ CHỦ ĐÍCH để module `payroll` phụ thuộc
// được vào `MonthlyRankQuery` — xem javadoc của interface đó. Trước F13, `task.rank` chứa thẳng entity
// `MonthlyRank` (stopgap A7 của F04, TODO(F13) "di dời sang module payroll") + repository của nó;
// F13 dời cả hai sang `payroll.entity`/`payroll.repository`, package này giờ CHỈ còn interface port.
//
// KHÔNG thêm entity/repository nào khác vào package này — nếu `task` cần đọc thêm dữ liệu do `payroll`
// sở hữu, thêm một port mới (named interface này), không phải mở lại toàn bộ package cho `payroll` xuyên thủng.
//
// Round A2 (owner Q6, 2026-10-12): `MonthlyRankQuery` (guard Rank D) đã gỡ cùng việc xếp hạng A/B/C/D. Package còn hai port:
// `PayrollCycleGateQuery` (khoá tiền task theo kỳ) và `PayrollPeriodQuery` (kỳ lương của task).
@org.springframework.modulith.NamedInterface("rank")
package xyz.hustlytasker.task.rank;
