// D3 (F13 checklist, 2026-08-30) — mở NamedInterface này CÓ CHỦ ĐÍCH để `payroll` (và bất kỳ module
// nào sau này cần ghi audit thật) phụ thuộc được vào `AuditLogService`, KHÔNG phụ thuộc thẳng vào
// `portal::entity`/`portal::repository` của `AuditLog` — giữ đúng nguyên tắc A1 "chỉ module sở hữu mới
// ghi bảng của nó" (F05), cùng hình dạng `review::storage` (F09 E3) mở đúng MỘT thứ module ngoài cần,
// không mở toang cả package.
//
// Trước lượt này, `portal` không mở bất kỳ NamedInterface nào — chứng minh cụ thể nằm ở việc khai
// `payroll -> portal::entity` sớm hơn (trước khi package này tồn tại) làm `ModulithTest` đỏ ngay lập
// tức với `IllegalArgumentException: No named interface named 'entity' found`.
@org.springframework.modulith.NamedInterface("audit")
package xyz.hustlytasker.portal.audit;
