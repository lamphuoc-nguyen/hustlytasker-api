// P8 Giai đoạn F (2026-09-05) — module MỚI, và là module đầu tiên của dự án nhận BYTE qua server.
//
// VÌ SAO LÀ MODULE RIÊNG chứ không nhét vào `user` hay `tenant`:
// bốn endpoint upload của P8 ghi vào HAI bảng thuộc HAI module khác nhau — `User` (avatar,
// paymentQr) và `Profile` (banner, logo). Cả hai đều cần cùng một việc: xử lý ảnh rồi đẩy lên R2.
// Đặt code đó vào một trong hai module sẽ bắt module kia phụ thuộc ngược, và với `tenant` thì điều
// đó ĐÓNG VÒNG ngay (xem dưới). Nên nó thành một module không phụ thuộc ai.
//
// ⚠️ VÌ SAO KHÔNG DÙNG LẠI `review::storage` (F06) — hai lý do độc lập, mỗi lý do đủ để loại:
//   1. VÒNG PHỤ THUỘC. `review` đã khai `tenant::entity/repository/service`, nên cạnh
//      `tenant -> review::storage` sẽ đóng vòng `tenant <-> review` và ModulithTest từ chối thẳng.
//      (`user -> review::storage` thì an toàn vì `review` không phụ thuộc `user` — nhưng làm một
//      nửa bằng đường này, một nửa bằng đường khác thì tệ hơn là làm cả hai cùng một đường.)
//   2. BẤT BIẾN KIẾN TRÚC CỦA F06. Javadoc `R2Storage` viết nguyên văn: "không method nào ở đây
//      nhận hay trả nội dung file lớn... Byte không bao giờ đi qua VPS 2GB" và "bất kỳ method mới
//      nào làm file đi qua server (proxy upload, tự transcode, tự tạo thumbnail) đều PHÁ bất biến
//      này". Thêm `putObject` vào đó là phá đúng câu cảnh báo đó. Module này vì thế có kho riêng,
//      với bất biến RIÊNG và hẹp hơn: chỉ ảnh NHỎ ĐÃ XỬ LÝ (sau webp thường vài chục KB), không
//      bao giờ là file gốc của người dùng.
//
// Phụ thuộc: chỉ `common::*`. Không module nào phụ thuộc ngược vào `media` ngoài `user`, `tenant` và — từ AF C2
// (2026-09-13) — `review` (khai `media::service`, cho preview ảnh dùng chung semaphore), nên không vòng nào tồn tại và không
// vòng nào có thể hình thành.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "common::exception"
        }
)
package xyz.hustlytasker.media;
