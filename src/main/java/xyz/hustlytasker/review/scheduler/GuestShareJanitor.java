package xyz.hustlytasker.review.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.repository.ShareLinkUnlockRepository;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * Người dọn dẹp của F08 — hiện có đúng một việc: xoá {@code ShareLinkUnlock} đã hết hạn.
 *
 * <p><b>Vì sao cần.</b> {@code GuestShareGateServiceImpl.unlock()} INSERT một dòng mỗi lần khách nhập
 * đúng mật khẩu, và {@code isUnlocked} chỉ <i>lọc</i> hạn (<code>expiresAt.isAfter(now)</code>) chứ
 * không xoá gì. Bảng không có TTL, không có ai dọn: với rate limit 5/phút/slug, trần lý thuyết là
 * ~7.200 dòng/ngày/link <b>từ chính người có mật khẩu</b>. Đây là F08-5 của vòng review 5 — lúc phát
 * hiện nó chưa phải lỗi tái hiện được, và đó chính là lý do phải làm bây giờ chứ không đợi nó thành lỗi.
 *
 * <p><b>Vì sao KHÔNG có worker riêng, khác {@link ReviewUploadJanitor}.</b> F1/F2 phải tách
 * {@code ReviewUploadJanitorWorker} vì mỗi phần tử cần một transaction riêng (gọi R2 để abort multipart,
 * rồi ghi 2 bảng — một phần tử hỏng không được kéo cả mẻ theo). Ở đây không có việc gì làm từng dòng:
 * một câu DELETE gộp là toàn bộ công việc, và transaction của nó nằm ngay trên
 * {@link ShareLinkUnlockRepository#deleteExpired} — đúng bài học F04-1 (query {@code @Modifying} gọi từ
 * {@code @Scheduled} mà không có transaction thì ném {@code TransactionRequiredException}, bị nuốt, và
 * cron chạy "xanh" mà không dọn được dòng nào).
 *
 * <p>Dùng {@link Clock} tiêm được (F05 A9) nên test cửa sổ hết hạn không cần {@code Thread.sleep} —
 * cùng lý do {@code ReviewUploadJanitor} dùng.
 *
 * <p><b>Xoá là an toàn, không phải mất mát.</b> Một dòng đã hết hạn không còn cấp quyền gì:
 * {@code isUnlocked} đã từ chối nó từ trước khi janitor chạy. Khách chỉ cần nhập lại mật khẩu — đúng
 * hành vi mà TTL sinh ra để tạo, nên việc dọn không đổi gì với người dùng.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GuestShareJanitor {

    private final ShareLinkUnlockRepository shareLinkUnlockRepository;
    private final Clock clock;

    /**
     * 03:40 mỗi ngày. Mỗi giờ như F1/F2 là thừa: không có tiền lưu trữ nào chảy trong lúc chờ (khác
     * multipart treo trên R2), và một dòng hết hạn nằm lại thêm vài giờ không cấp thêm quyền gì.
     */
    @Scheduled(cron = "0 40 3 * * *")
    public void purgeExpiredShareLinkUnlocks() {
        int deleted = shareLinkUnlockRepository.deleteExpired(LocalDateTime.now(clock));
        if (deleted > 0) {
            log.info("F08 janitor: đã xoá {} bản ghi ShareLinkUnlock hết hạn", deleted);
        }
    }
}
