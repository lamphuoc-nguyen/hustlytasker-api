package xyz.hustlytasker.review.dto.request;

/**
 * F08 §5.6(a) — cái mà A0 tìm ra khi đọc lại sequence theo toạ độ {@code y}: cả comment (msg#22) lẫn
 * quyết định (msg#38) đều KHÔNG bắt buộc phải có {@code GuestSession} sẵn. Điều kiện 401 thật sự là
 * {@code [không session VÀ body không có guest]} — nghĩa là body của cả hai endpoint có thể tự mang
 * theo tên+email để tạo danh tính ngay tại chỗ, không cần gọi {@code POST /identity} trước.
 *
 * <p>Interface này tồn tại để {@code GuestShareController} không phải viết hai lần cùng một cặp
 * getter khi chuyền xuống {@code GuestSessionService.resolveGuestForWrite} — và quan trọng hơn, để
 * một request DTO mới của Giai đoạn D/E không thể "quên" mất nhánh inline đó.
 *
 * <p>KHÔNG có {@code @NotBlank}: hai trường này hợp lệ khi vắng mặt (khách đã có token). Kiểm tra
 * "có đủ danh tính hay không" là việc của {@code resolveGuestForWrite}, không phải của bean
 * validation — bean validation không nhìn thấy header {@code X-Guest-Token}.
 */
public interface GuestIdentityFields {

    String getGuestName();

    String getGuestEmail();
}
