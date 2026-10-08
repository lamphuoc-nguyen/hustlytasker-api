package xyz.hustlytasker.review.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.scheduling.ScheduledJobLock;
import xyz.hustlytasker.review.entity.CommentAttachment;
import xyz.hustlytasker.review.repository.CommentAttachmentRepository;
import xyz.hustlytasker.review.storage.R2Storage;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * RV D6 ({@code Q-RV-8} "dọn mồ côi") — ảnh đính kèm được PUT lên R2 qua {@code initiate} nhưng không bao giờ được gắn
 * vào comment (người dùng đóng tab, đổi ý, request tạo comment lỗi) nằm lại và tính tiền lưu trữ — cùng lý do tồn tại
 * của janitor F1 cho upload video.
 *
 * <p>Không có bảng "chờ" nào (D-RV-9: không migration): nguồn sự thật là chính R2. Liệt kê dưới
 * {@code review-attach/}, đọc {@code attachmentId} ở đoạn thứ 4 của key
 * ({@code review-attach/{workspaceId}/{userId}/{attachmentId}/{tên}}), object nào quá {@link #ORPHAN_AGE} mà không có
 * dòng {@code CommentAttachment} cùng id thì xoá. Tuổi tối thiểu 24 giờ = TTL vé PUT (1 giờ) cộng dư rộng — một ảnh vừa
 * PUT xong mà comment đang được gõ không bao giờ bị dọn.
 *
 * <p>Một object hỏng không làm cả lượt chết: bọc try/catch từng key (khuôn {@code ReviewUploadJanitor}). Mỗi ngày một lần,
 * 04:00 — sau khung dọn dẹp 03:00–03:50 mà các janitor khác đang xếp hàng (H20: pool scheduler = 1, mọi cron tuần tự; đây là
 * cron thứ 14 và nó GỌI MẠNG — ListObjectsV2 + DeleteObject — nên đứng cuối khung để không chặn cron nào khác).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CommentAttachmentJanitor {

    /** OC E1 — tên khoá {@code ScheduledJobLock}: một lượt quét R2 trên toàn cụm. */
    public static final String LOCK_ORPHANS = "review.comment-attachment-orphans";

    static final String PREFIX = "review-attach/";
    static final Duration ORPHAN_AGE = Duration.ofHours(24);

    private final R2Storage r2Storage;
    private final CommentAttachmentRepository attachmentRepository;
    private final Clock clock;
    private final ScheduledJobLock jobLock;

    @Scheduled(cron = "0 0 4 * * *")
    public void sweepOrphans() {
        jobLock.runExclusive(LOCK_ORPHANS, () -> {
            int deleted = sweepOrphansNow();
            if (deleted > 0) {
                log.info("RV D6 janitor: đã xoá {} ảnh đính kèm mồ côi trên R2", deleted);
            }
        });
    }

    /** Tách ra để test gọi thẳng mà không chờ cron. @return số object đã xoá. */
    public int sweepOrphansNow() {
        Instant cutoff = clock.instant().minus(ORPHAN_AGE);
        List<R2Storage.ListedObject> objects = r2Storage.listObjects(PREFIX);
        if (objects.isEmpty()) {
            return 0;
        }
        Set<String> candidateIds = new HashSet<>();
        for (R2Storage.ListedObject object : objects) {
            String id = attachmentIdOf(object.key());
            if (id != null && object.lastModified() != null && object.lastModified().isBefore(cutoff)) {
                candidateIds.add(id);
            }
        }
        if (candidateIds.isEmpty()) {
            return 0;
        }
        Set<String> claimed = new HashSet<>();
        attachmentRepository.findAllById(candidateIds).stream().map(CommentAttachment::getId).forEach(claimed::add);

        int deleted = 0;
        for (R2Storage.ListedObject object : objects) {
            String id = attachmentIdOf(object.key());
            if (id == null || !candidateIds.contains(id) || claimed.contains(id)) {
                continue;
            }
            try {
                r2Storage.deleteObject(object.key());
                deleted++;
            } catch (Exception e) {
                log.warn("RV D6 janitor: không xoá được object mồ côi {}: {}", object.key(), e.getMessage());
            }
        }
        return deleted;
    }

    /** {@code review-attach/{ws}/{user}/{attachmentId}/{tên}} ⇒ attachmentId; key không đúng hình dạng ⇒ null (bỏ qua, không xoá). */
    static String attachmentIdOf(String key) {
        String[] parts = key.split("/");
        if (parts.length < 5 || !PREFIX.equals(parts[0] + "/")) {
            return null;
        }
        return parts[3];
    }
}
