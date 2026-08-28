// F09 E3 (2026-08-27): mở NamedInterface này CÓ CHỦ ĐÍCH — trước đây `review` không expose gì cả, nên
// không module nào phụ thuộc được vào nó (xem `review/package-info.java`). `portal` cần đọc
// `ReviewAsset`/`ReviewVersion` để dựng danh sách tài liệu tải về (§3 "ShareDocumentActions" của F09,
// không có trong sequence diagram). Đây là chiều ĐỌC — không entity nào của `portal` GHI vào bảng của
// `review` (nguyên tắc A1 của F05 vẫn giữ nguyên).
@org.springframework.modulith.NamedInterface("entity")
package xyz.hustlytasker.review.entity;
