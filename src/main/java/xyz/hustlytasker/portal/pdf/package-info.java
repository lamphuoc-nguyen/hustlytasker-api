// F14 Giai đoạn C (2026-09-01) — mở NamedInterface này CÓ CHỦ ĐÍCH để module `finance` (writer thật của
// Invoice từ D1) phụ thuộc được vào `InvoicePdfRenderer`, KHÔNG phụ thuộc thẳng vào `portal::service`/
// `portal::dto-response`. Đúng khuôn `portal.audit`/`portal.invoice` — `portal` khai interface + DTO đọc,
// `finance` cung cấp payload của riêng nó (không phải entity `Invoice`, msg#31 nhận thẳng một pdfPayload
// từ request, không đọc `Invoice.filePath`). `InvoicePdfData`/`InvoicePdfItem` chỉ mang 7+4 trường renderer
// THẬT SỰ đọc (xác nhận bằng cách đọc toàn bộ `OpenPdfInvoiceRenderer`) — không phải toàn bộ
// `PortalSnapshotResponse.PortalInvoice` (12 trường, 5 trường thừa chỉ JSON API của portal cần:
// id/status/downloadable/workspaceId/clientId). `toPortalInvoice()` của `PortalInvoiceServiceImpl` — nguồn
// whitelist DUY NHẤT — không đổi; `loadForPdf` chỉ thêm một bước ánh xạ nhỏ ở cuối sang kiểu này.
@org.springframework.modulith.NamedInterface("pdf")
package xyz.hustlytasker.portal.pdf;
