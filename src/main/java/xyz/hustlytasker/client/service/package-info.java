// F14 D2 (2026-08-30) — mở NamedInterface này CÓ CHỦ ĐÍCH để `finance` phụ thuộc được vào
// `ClientBillingService`, KHÔNG phụ thuộc `client::repository` rồi tự `save()`/ghi trực tiếp
// `Client.depositBalance` — giữ đúng nguyên tắc A1 (F05) "chỉ module sở hữu mới ghi bảng của nó", cùng
// hình dạng `portal::audit` (F13 D3) mở cho `payroll`/`finance` ghi `AuditLog` mà không mở toang
// `portal::entity`/`portal::repository`.
//
// Đây là service ĐẦU TIÊN của module `client` — trước F14, `client` chỉ có `client::entity`/
// `client::repository`, cả hai đọc-only (comment gốc ở `Client.java`: "module này VẪN CHỈ ĐỌC"). F14 là
// lượt đầu tiên module này có một đường ghi thật, và nó bị khoanh vùng trong đúng interface hẹp này.
@org.springframework.modulith.NamedInterface("service")
package xyz.hustlytasker.client.service;
