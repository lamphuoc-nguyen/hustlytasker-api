package xyz.hustlytasker.review.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.impl.ReviewImagePreviewGenerator;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * AF C4 (OPEN_ITEMS N45 (2)) — lưới bền của preview ảnh: ảnh READY còn sống chưa có kết luận preview (dữ liệu import lúc
 * cutover, ảnh READY trước bản vá, lượt sinh hỏng tạm, hàng đợi tràn, restart giữa chừng) được nộp lại vào executor của
 * {@link ReviewImagePreviewGenerator}.
 *
 * <p><b>Chỉ SELECT + nộp, không render.</b> Pool scheduler của dự án là MỘT thread (F16 D13, javadoc
 * {@code HustlytaskerApiApplication}); render ở đây sẽ chặn {@code reconcileStuckProcessingVersions} (nhịp 10 phút người dùng
 * cảm nhận được) hàng phút. Idempotent theo cấu tạo: generator bỏ qua version đang chạy, và CAS preview chỉ ghi khi chưa có
 * kết luận — không cần lock (D2).
 *
 * <p>Nhịp {@code 0 2/10}: phút 02, 12, … — không trùng :05/10, :15, :25, :45 của {@code ReviewUploadJanitor}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewPreviewJanitor {

    private final ReviewProperties properties;
    private final ReviewVersionRepository versionRepository;
    private final ReviewImagePreviewGenerator previewGenerator;
    private final Clock clock;

    @Scheduled(cron = "0 2/10 * * * *")
    public int submitPendingPreviews() {
        ReviewProperties.Preview config = properties.getPreview();
        LocalDateTime readyBefore = LocalDateTime.now(clock).minusMinutes(config.getJanitorMinAgeMinutes());
        List<String> candidates = versionRepository.findPreviewCandidateIds(ReviewMediaKind.IMAGE, ReviewPipelineStatus.READY,
                readyBefore, Limit.of(Math.max(1, config.getJanitorBatchSize())));
        int submitted = 0;
        for (String versionId : candidates) {
            if (previewGenerator.submit(versionId)) {
                submitted++;
            }
        }
        if (submitted > 0) {
            log.info("AF C4: nộp {} / {} ảnh chưa có preview vào hàng sinh", submitted, candidates.size());
        }
        return submitted;
    }
}
