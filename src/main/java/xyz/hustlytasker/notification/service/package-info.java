// F12 Giai đoạn C — lớp service ĐẦU TIÊN module `notification` từng có. Trước pha này module chỉ là
// `entity` + `repository`: một chỗ để F03-F11 GHI thông báo vào, không có ai ĐỌC ra và không có luật
// nào gác việc gửi email.
//
// NamedInterface này mở ra cho module khác đúng HAI thứ:
//   NotificationEmailGate      — cổng gác email (msg#10-17). `task` và `tenant` gọi vào đây để 5 chỗ
//                                gửi email vốn VÔ ĐIỀU KIỆN từ F03/F04 bắt đầu tôn trọng
//                                NotificationPreference. Xem javadoc của chính interface đó.
//   NotificationActionsService — chuông + preference + huỷ đăng ký; `createInternal`/`createBulkInternal`
//                                là nửa nội bộ, dùng bởi scheduler hạn chót của `task`.
//
// CHIỀU NGƯỢC VẪN KHÔNG TỒN TẠI: `notification` không phụ thuộc `task`/`tenant`/`portal`. Cổng gác
// nhận vào một `Notification` đã lưu và một callback nhận địa chỉ email — nó KHÔNG biết email đó là
// thư giao task hay thư mời workspace, nên không cần biết gì về hai module kia.
@org.springframework.modulith.NamedInterface("service")
package xyz.hustlytasker.notification.service;
