// F15 D1 (2026-09-01) — mở NamedInterface này CÓ CHỦ ĐÍCH để module `crm` (CrmActions/ShareLinkActions)
// phụ thuộc được vào `ClientShareLinkAdminService`, KHÔNG phụ thuộc thẳng vào `portal::entity`/
// `portal::repository` của `ClientShareLink` — package đó chưa từng và vẫn không expose NamedInterface nào
// (xem `portal/package-info.java`: 9 bảng của `portal` không mở entity trực tiếp cho bất kỳ module ngoài
// nào). Đúng nguyên tắc A1 (F05) "chỉ module sở hữu mới ghi bảng của nó", cùng hình dạng `portal::audit`
// (F13 D3)/`portal::invoice` (F14 D1): `portal` khai VÀ tự implement interface này (khác `portal::invoice`,
// nơi `finance` mới là bên implement) — vì `portal` vẫn là chủ sở hữu DUY NHẤT của `ClientShareLink`, không
// có sự đảo chiều nào cần tránh ở đây (khác F14 D1's `finance -> portal::invoice`, nơi `portal` từng ĐỌC
// một bảng mà `finance` sắp SỞ HỮU).
//
// Cạnh biên dịch DUY NHẤT là `crm -> portal::sharelink` — không có cạnh ngược `portal -> crm::*` nào.
@org.springframework.modulith.NamedInterface("sharelink")
package xyz.hustlytasker.portal.sharelink;
