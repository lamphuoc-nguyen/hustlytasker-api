package xyz.hustlytasker.portal.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Cấu hình của module {@code portal}, bind từ khối {@code app.portal.*}. Khoá {@code app.*} thứ năm của
 * dự án, sau {@code jwt}/{@code cors}/{@code review}/{@code notification}/{@code auth}.
 *
 * <p><b>Vì sao mint cả một lớp cho đúng một giá trị</b> thay vì hằng số trong service: đó chính là
 * F08-10. TTL mở khoá của F08 lúc đầu chỉ sống trong {@code ReviewProperties.Share.unlockTtlHours} mà
 * không có dòng nào trong {@code application.yml}, nghĩa là <b>prod không đổi được nếu không
 * redeploy</b> — phải vá lại sau. Ở đây làm đúng ngay từ lượt đầu: khoá có mặt trong
 * {@code application.yml} kèm biến môi trường {@code PORTAL_UNLOCK_TTL_HOURS}.
 *
 * <p><b>Không thêm vào {@code application-prod.yml} lẫn {@code env.example}, có chủ ý.</b> File prod
 * chỉ mang những khoá cần khác default (xem chính khối {@code notification} ở đó, nơi ba trong bốn
 * khoá được cố ý bỏ qua), và {@code env.example} không giữ nút vặn tuỳ chọn nào — kể cả
 * {@code REVIEW_SHARE_UNLOCK_TTL_HOURS}, người anh em trực tiếp của khoá này, cũng không có ở đó.
 */
@Component
@ConfigurationProperties(prefix = "app.portal")
@Getter
@Setter
public class PortalProperties {

    /**
     * H7 — TTL của {@code ClientShareLinkUnlock}: sau ngần này giờ, khách phải nhập lại mật khẩu link.
     *
     * <p>24 giờ, cùng con số {@code app.review.share.unlock-ttl-hours} của F08 và vì cùng một lý do:
     * đủ cho một phiên xem thật, đủ ngắn để một máy mượn không mở được cổng vào hôm sau. Không phải
     * giá trị lấy từ diagram nào — ba SVG của F09 <b>không vẽ</b> luồng nhập mật khẩu (đó chính là lý
     * do H7 được hoãn tới tận bây giờ), nên con số này là lựa chọn, và nó bám theo tiền lệ gần nhất
     * thay vì tự phát minh.
     */
    private int unlockTtlHours = 24;
}
