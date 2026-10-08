// Notification — F12 · trung tâm thông báo (chuông in-app, tuỳ chọn nhận email, digest theo giờ/ngày,
// link huỷ nhận email). Trước F12 module này chỉ có `entity` + `repository`: một chỗ để F03-F11 GHI thông
// báo vào, không có ai ĐỌC ra. F12 Giai đoạn B thêm NotificationPreference, các finder, DTO và tiện ích
// token; Giai đoạn C thêm `service`/`controller`/`scheduler` — lớp service đầu tiên module này từng có,
// và cùng với nó là NotificationEmailGate, cổng DUY NHẤT được phép gửi email cho một dòng Notification.
//
// `notification::service` là NamedInterface MỞ RA cho module khác (`task` và `tenant` gọi vào cổng email
// để 5 chỗ gửi thư vốn vô điều kiện từ F03/F04 bắt đầu tôn trọng NotificationPreference).
// `notification::scheduler` và `notification::controller` thì KHÔNG mở — không ai ngoài Spring gọi chúng.
//
// MODULE NÀY SỞ HỮU 2 BẢNG:
//   Notification (map từ F03, hoàn tất parity ở F12), NotificationPreference (F12 — có sẵn trong
//   V1__baseline.sql từ đầu, chưa từng có code Java nào chạm vào trước pha này)
// Thêm bảng mới thì thêm vào danh sách này TRONG CÙNG LƯỢT — bài học F08-11 mà `portal/package-info.java`
// đã ghi: ModulithTest kiểm allowedDependencies chứ KHÔNG kiểm comment.
//
// PushSubscription (V1__baseline.sql:1180) CÓ bảng nhưng CỐ Ý chưa map — quyết định D3 của F12 xếp web push
// (VAPID JWT + mã hoá payload aes128gcm theo RFC 8291) là KHOẢNG TRỐNG CÓ TÊN của pha này, không phải việc
// bị bỏ quên. VAPID_PUBLIC_KEY/VAPID_PRIVATE_KEY vẫn nằm trong `.env` và vẫn chưa có dòng code nào đọc.
//
// ⚠️ TRƯỚC F12 MODULE NÀY KHÔNG KHAI allowedDependencies, tức là KHÔNG BỊ GIỚI HẠN. Khoảnh khắc thuộc tính
// đó xuất hiện, module lật sang chế độ whitelist-only và MỌI cạnh phải có mặt ngay từ commit đầu tiên —
// một danh sách thiếu không phải là "bước đầu nhỏ hơn", nó là ModulithTest đỏ. Danh sách dưới đây vì thế
// khai đủ cho cả Giai đoạn C, không chỉ cho code đang có ở Giai đoạn B:
//
//   common::entity        — BaseEntity (NotificationPreference có cả createdAt lẫn updatedAt, khác
//                           Notification). Cạnh này KHÔNG có trong dự kiến của checklist Giai đoạn A; nó lộ
//                           ra lúc viết entity thật, xem khối "Giai đoạn B" của F12_NOTIFICATIONS_CHECKLIST.
//   common::exception     — AppException/ErrorCode cho nhánh token huỷ đăng ký và 404 đồng nhất.
//   common::util          — IpUtil, cho rate limit của HAI route huỷ nhận công khai. Cạnh THỨ BẢY, và
//                           lại là một cạnh không có trong dự kiến: Giai đoạn A liệt kê 5, Giai đoạn B
//                           phát hiện `common::entity` là cạnh thứ 6, và cạnh này chỉ lộ ra khi
//                           controller thật được viết. Bài học lặp lại đúng hai lần: danh sách cạnh
//                           KHÔNG suy được từ kế hoạch, chỉ suy được từ code đã viết.
//   common::dto-response  — ApiResponse, thứ mọi controller trong repo này trả về.
//   auth::service         — EmailService (gửi email thông báo + digest) và RateLimitService (endpoint huỷ
//                           đăng ký công khai).
//   user::entity          — cạnh KHÔNG hiển nhiên, và là vấn đề THIẾT KẾ chứ không chỉ khai báo:
//   user::repository        Notification chỉ lưu userId, và KHÔNG bảng nào của F12 mang địa chỉ email. Cả
//                           cổng email lẫn cron digest vì thế đều phải resolve userId → User.email trước khi
//                           gửi được bất cứ thứ gì (đúng khuôn TaskCommentActionsServiceImpl:423 của F11).
//                           Diagram giấu điều này vì maybeSendNotificationEmail của nó được caller đưa sẵn
//                           địa chỉ.
//
// CHIỀU NGƯỢC LẠI KHÔNG TỒN TẠI VÀ KHÔNG ĐƯỢC THÊM: `notification` KHÔNG phụ thuộc `task`. `task` (và
// `portal`, `review`) đã khai `notification::entity`/`notification::repository` từ F04 — thêm cạnh ngược
// sẽ đóng đúng cái vòng Spring Modulith từ chối thẳng. Module này không cần biết gì về Task: title/body đã
// là chuỗi tiếng Việt render sẵn trên chính dòng Notification lúc tạo, nên email digest không phải tra
// ngược lại Task nguồn để dựng nội dung.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "common::entity",
                "common::exception",
                "common::dto-response",
                "common::util",
                // OC E1 (Q-OC-17 = a): ScheduledJobLock cho NotificationDigestScheduler.
                "common::scheduling",
                "auth::service",
                "user::entity",
                "user::repository"
        }
)
package xyz.hustlytasker.notification;
