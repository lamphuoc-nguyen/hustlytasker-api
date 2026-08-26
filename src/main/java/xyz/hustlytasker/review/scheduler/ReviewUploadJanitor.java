package xyz.hustlytasker.review.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.UploadSession;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.UploadSessionRepository;
import xyz.hustlytasker.review.service.ReviewPipelineService;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Ba người dọn dẹp của F06 (Giai đoạn F1/F2 + F3).
 *
 * <p>F1 và F2 tồn tại vì cùng một lý do: giữa {@code initiate} và {@code complete}, server không biết
 * gì cả — trình duyệt đang PUT thẳng lên R2. Người dùng đóng tab, mất mạng, hay đổi ý thì không có
 * request nào báo cho ta. Không có janitor, những phiên đó nằm lại mãi ở {@code UPLOADING} và
 * multipart treo trên R2 <b>vẫn tính tiền lưu trữ</b>.
 *
 * <p>Mỗi phần tử được xử lý trong transaction riêng (F1/F2 qua {@link ReviewUploadJanitorWorker}), và bọc
 * try/catch riêng — đúng khuôn {@code WorkspaceHardDeleteScheduler} của F02: một phần tử hỏng không
 * được phép làm cả mẻ dọn đêm đó chết theo.
 *
 * <p>F3 sinh sau hai cái kia (2026-08-25) và có lý do khác hẳn: nó không dọn rác, nó <b>hứng sự kiện
 * bị mất</b>. Xem javadoc của {@code ReviewPipelineService#reconcileWithMux}.
 *
 * <p>Dùng {@link Clock} tiêm được (F05 A9) nên test cửa sổ hết hạn không cần {@code Thread.sleep}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewUploadJanitor {

    private final ReviewProperties properties;
    private final UploadSessionRepository uploadSessionRepository;
    private final ReviewVersionRepository versionRepository;
    private final ReviewUploadJanitorWorker worker;
    private final ReviewPipelineService pipelineService;
    private final Clock clock;

    /** F1 / edge8: phiên quá hạn mà chưa complete cũng chưa abort. */
    @Scheduled(cron = "0 15 * * * *")
    public void expireInflightUploads() {
        List<UploadSession> expired = uploadSessionRepository.findExpiredInflight(LocalDateTime.now(clock));
        if (expired.isEmpty()) {
            return;
        }
        log.info("F06 janitor: {} phiên upload quá hạn cần dọn", expired.size());
        for (UploadSession session : expired) {
            try {
                worker.expireOne(session);
            } catch (RuntimeException e) {
                log.error("F06 janitor: không dọn được phiên {}", session.getId(), e);
            }
        }
    }

    /**
     * F2 / edge7: version kẹt ở {@code UPLOADED}.
     *
     * <p>Đây là mẻ lưới hứng những gì lọt qua edge2: {@code completeUpload} đã claim sang UPLOADED
     * rồi chết trước khi kịp {@code driveCompletion} (process bị kill, DB rớt giữa chừng). Nếu edge2
     * bị ai đó gỡ đi, chính janitor này sẽ là nơi triệu chứng xuất hiện — mỗi ngày một ít.
     */
    @Scheduled(cron = "0 45 * * * *")
    public void reconcileStuckUploadedVersions() {
        LocalDateTime threshold = LocalDateTime.now(clock)
                .minusMinutes(properties.getUpload().getStuckUploadedMinutes());
        List<ReviewVersion> stuck = versionRepository
                .findByPipelineStatusAndUpdatedAtBefore(ReviewPipelineStatus.UPLOADED, threshold);
        for (ReviewVersion version : stuck) {
            try {
                worker.failStuckUploaded(version.getId(), version.getWorkspaceId());
            } catch (RuntimeException e) {
                log.error("F06 janitor: không đánh FAILED được version {}", version.getId(), e);
            }
        }
        if (!stuck.isEmpty()) {
            log.warn("F06 janitor: {} version kẹt ở UPLOADED đã bị đánh FAILED", stuck.size());
        }
    }

    /**
     * F3: version kẹt ở {@code PROCESSING} — webhook của Mux có thể đã lạc mất.
     *
     * <p><b>Không có worker riêng ở đây</b>, khác F1/F2: {@code reconcileWithMux} đã là
     * {@code @Transactional} trên một bean KHÁC, nên lời gọi này đi qua proxy đúng như mong muốn.
     * Vòng lặp vẫn bọc try/catch từng phần tử theo đúng khuôn hai cái trên.
     *
     * <p>Chạy 10 phút một lần chứ không phải mỗi giờ như F1/F2: đây là thứ duy nhất đứng giữa "video
     * xong rồi" và "người dùng nhìn thấy nó xong", nên độ trễ ở đây là độ trễ người dùng cảm nhận
     * được. Quét khi không có gì kẹt tốn đúng một câu SELECT.
     */
    @Scheduled(cron = "0 5/10 * * * *")
    public void reconcileStuckProcessingVersions() {
        LocalDateTime threshold = LocalDateTime.now(clock)
                .minusMinutes(properties.getUpload().getStuckProcessingMinutes());
        List<ReviewVersion> stuck = versionRepository
                .findByPipelineStatusAndUpdatedAtBefore(ReviewPipelineStatus.PROCESSING, threshold);
        if (stuck.isEmpty()) {
            return;
        }
        log.info("F06 janitor F3: {} version kẹt ở PROCESSING, đang đối chiếu với Mux", stuck.size());
        for (ReviewVersion version : stuck) {
            try {
                pipelineService.reconcileWithMux(version.getId());
            } catch (RuntimeException e) {
                // Mux lỗi/timeout: KHÔNG đánh FAILED, chỉ bỏ qua để lượt sau hỏi lại. Cùng lý lẽ với
                // E2 — đánh FAILED là chốt cửa vĩnh viễn, còn đây mới chỉ là "chưa hỏi được".
                log.error("F06 janitor F3: không đối chiếu được version {}", version.getId(), e);
            }
        }
    }
}
