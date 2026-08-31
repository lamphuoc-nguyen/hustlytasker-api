// D1 (F14 checklist, 2026-08-30) — mở NamedInterface này CÓ CHỦ ĐÍCH để module `finance` (writer thật của
// `Invoice`/`InvoiceItem` từ nay) phụ thuộc được vào `InvoicePortalQuery`, KHÔNG phụ thuộc thẳng vào
// `portal::entity`/`portal::repository` (hai package đó không còn map Invoice nữa). Đúng khuôn
// `task.rank`/`MonthlyRankQuery` mà F13 D1 mở lần đầu tiên trong dự án: `portal` khai interface đọc-only,
// `finance` cung cấp bean implement (`finance.invoice.InvoicePortalQueryAdapter`). Cạnh biên dịch DUY NHẤT
// là `finance -> portal::invoice` — không có cạnh ngược, nên `portal` không cần khai bất kỳ
// `finance::*` nào trong package-info của chính nó.
@org.springframework.modulith.NamedInterface("invoice")
package xyz.hustlytasker.portal.invoice;
