package xyz.hustlytasker.portal.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.portal.repository.ClientShareLinkUnlockRepository;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * H7 — người dọn dẹp của {@code portal}, hiện có đúng một việc: xoá {@code ClientShareLinkUnlock} đã hết
 * hạn. Cron ĐẦU TIÊN của module {@code portal}; mọi cron trước đó thuộc {@code review}/{@code auth}/
 * {@code tenant}/{@code notification}.
 *
 * <p><b>Vì sao có ngay từ lượt đầu, không để lại làm lời hứa.</b> {@code unlock()} INSERT một dòng mỗi
 * lần khách nhập đúng mật khẩu, và {@code isUnlocked} chỉ <i>lọc</i> hạn chứ không xoá gì. Bảng không có
 * TTL tự động. F08 gặp đúng tình huống này và {@code V8} chỉ để lại một comment hứa "a future cleanup" —
 * lời hứa đó nằm im tới tận F08-5 của vòng review 5 mới được trả. Ở đây trả trước.
 *
 * <p><b>Xoá là an toàn, không phải mất mát.</b> Một dòng đã hết hạn không cấp quyền gì nữa —
 * {@code isUnlocked} đã từ chối nó từ trước khi janitor chạy. Khách chỉ cần nhập lại mật khẩu, đúng hành
 * vi mà TTL sinh ra để tạo.
 *
 * <p>⚠️ <b>H20 (pool = 1).</b> Đây là cron thứ 12 của dự án và tất cả vẫn chạy tuần tự trên MỘT thread.
 * Cron này an toàn với ràng buộc đó vì nó là một câu {@code DELETE} thuần trên một bảng nhỏ, <b>không gọi
 * mạng ra ngoài</b> — khác hẳn sweep đối soát Stripe mà F17 D8 sắp thêm, thứ đã làm F17 D10 phải mở lại.
 * 03:50 xếp sau {@code GuestShareJanitor} (03:40) để hai việc cùng loại không chồng lên nhau trong khung
 * dọn dẹp 03:00–03:50.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PortalShareJanitor {

    private final ClientShareLinkUnlockRepository unlockRepository;
    private final Clock clock;

    /**
     * 03:50 mỗi ngày. Mỗi giờ là thừa: không có tiền lưu trữ nào chảy trong lúc chờ (khác multipart treo
     * trên R2), và một dòng hết hạn nằm lại thêm vài giờ không cấp thêm quyền gì.
     */
    @Scheduled(cron = "0 50 3 * * *")
    public void purgeExpiredPortalUnlocks() {
        int deleted = unlockRepository.deleteExpired(LocalDateTime.now(clock));
        if (deleted > 0) {
            log.info("H7 janitor: đã xoá {} bản ghi ClientShareLinkUnlock hết hạn", deleted);
        }
    }
}
