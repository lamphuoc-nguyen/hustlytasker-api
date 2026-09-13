package xyz.hustlytasker.review.service.impl;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import xyz.hustlytasker.media.service.ImagePreviewOutcome;
import xyz.hustlytasker.media.service.MediaService;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.storage.R2Storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * AF C2 (OPEN_ITEMS N45 (2), Q-AF-4 = (a) chốt 2026-09-13) — sinh bản preview ~1600px (webp) cho ảnh review, thứ link khách
 * TẮT tải được nhận thay cho bản gốc.
 *
 * <h2>Luồng hệ cũ và chỗ cố ý khác</h2>
 * Hệ cũ ({@code lib/review/image-preview.ts}) sinh bằng {@code sharp} ở server, lười ở lượt xem đầu, cache R2 theo key cố định.
 * Java giữ LUỒNG (server sinh, cache R2, 1600/webp 78) nhưng không chép hai chi tiết: hệ cũ sinh <b>đồng bộ trong request của
 * khách</b> và nạp <b>cả file vào RAM</b>. Ở đây nguồn stream ra file tạm, render trên file, và việc chạy trên executor riêng.
 *
 * <h2>Vì sao executor riêng là FIELD của bean này</h2>
 * <ul>
 *   <li>Không dùng {@code applicationTaskExecutor} (listener Modulith, email, thông báo dùng chung): 8 thread, hàng đợi không
 *       trần — một lượt up 300 ảnh sẽ đẩy mọi thứ khác ra sau cả hàng preview.</li>
 *   <li>Không khai thành bean {@code Executor}: auto-config lùi {@code applicationTaskExecutor} khi có bean {@code Executor}, tức
 *       đổi executor của MỌI {@code @Async} (xem javadoc {@code AsyncConfig}).</li>
 *   <li>Một thread: ImageMagick đã có semaphore dùng chung với avatar/logo; thread thứ hai chỉ chờ semaphore.</li>
 * </ul>
 *
 * <h2>Không có sự kiện bền — trạng thái nằm ở cột DB</h2>
 * Ảnh READY chưa có kết luận preview ({@code previewKey}/{@code previewFailedAt} cùng NULL) CHÍNH LÀ hàng đợi bền:
 * {@code ReviewPreviewJanitor} quét nó 10 phút một lần. Việc trong RAM mất (restart, tràn hàng) thì lượt quét sau nhặt lại.
 * Không nghe {@code ReviewVersionReadyEvent}: Modulith ghi thêm một dòng {@code event_publication} cho mỗi listener của sự kiện
 * bền — thêm listener là đổi dữ liệu của luồng đồng bộ Task mà không được gì.
 */
@Slf4j
@Component
public class ReviewImagePreviewGenerator {

    static final String PREVIEW_CONTENT_TYPE = "image/webp";

    /** Kết quả một lượt {@link #generate} — cho log/test; trạng thái thật nằm ở cột DB. */
    public enum Result { SKIPPED, READY, UNAVAILABLE, RETRY_LATER }

    private final ReviewProperties properties;
    private final ReviewVersionRepository versionRepository;
    private final R2Storage r2Storage;
    private final MediaService mediaService;
    private final Clock clock;
    private final ThreadPoolExecutor executor;
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    public ReviewImagePreviewGenerator(ReviewProperties properties,
                                       ReviewVersionRepository versionRepository,
                                       R2Storage r2Storage,
                                       MediaService mediaService,
                                       Clock clock) {
        this.properties = properties;
        this.versionRepository = versionRepository;
        this.r2Storage = r2Storage;
        this.mediaService = mediaService;
        this.clock = clock;
        AtomicInteger sequence = new AtomicInteger();
        this.executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(Math.max(1, properties.getPreview().getQueueCapacity())),
                runnable -> {
                    Thread thread = new Thread(runnable, "review-preview-" + sequence.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /** {@code reviews/{ws}/previews/{versionId}.webp} — theo versionId: bản copy H6 dùng chung {@code r2Key} của nguồn. */
    static String previewKeyFor(ReviewVersion version) {
        return "reviews/" + version.getWorkspaceId() + "/previews/" + version.getId() + ".webp";
    }

    /** Nộp SAU khi transaction hiện tại commit (không có transaction ⇒ nộp ngay) — thread preview không được đọc hàng chưa commit. */
    public void submitAfterCommit(String versionId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    submit(versionId);
                }
            });
            return;
        }
        submit(versionId);
    }

    /** @return {@code false} nếu version đang chờ/chạy sẵn hoặc hàng đợi đầy (janitor sẽ nhặt lại) */
    public boolean submit(String versionId) {
        if (!inFlight.add(versionId)) {
            return false;
        }
        try {
            executor.execute(() -> {
                try {
                    generate(versionId);
                } catch (RuntimeException e) {
                    log.error("AF C2: sinh preview lỗi không phân loại được cho versionId={} — janitor sẽ thử lại", versionId, e);
                } finally {
                    inFlight.remove(versionId);
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            inFlight.remove(versionId);
            log.debug("AF C2: hàng đợi preview đầy, bỏ lượt nộp versionId={} — janitor nhặt lại", versionId);
            return false;
        }
    }

    /** Một lượt sinh ĐỒNG BỘ — chỉ executor ở trên (và test) gọi. Không bao giờ chạy trong transaction. */
    public Result generate(String versionId) {
        ReviewVersion version = versionRepository.findById(versionId).orElse(null);
        if (version == null || version.getMediaKind() != ReviewMediaKind.IMAGE
                || version.getPipelineStatus() != ReviewPipelineStatus.READY || version.getDeletedAt() != null
                || version.getR2Key() == null || version.getPreviewKey() != null || version.getPreviewFailedAt() != null) {
            return Result.SKIPPED;
        }
        ReviewProperties.Preview config = properties.getPreview();
        if (version.getSizeBytes() != null && version.getSizeBytes() > config.getMaxSourceBytes()) {
            return markUnavailable(version, "nguồn " + version.getSizeBytes() + " byte > trần " + config.getMaxSourceBytes());
        }

        Path source = null;
        Path target = null;
        try {
            source = Files.createTempFile("review-preview-in-", ".bin");
            target = Files.createTempFile("review-preview-out-", ".webp");
            try (InputStream in = r2Storage.openObjectStream(version.getR2Key())) {
                Files.copy(in, source, StandardCopyOption.REPLACE_EXISTING);
            }
            ImagePreviewOutcome outcome = mediaService.renderPreview(source, target, config.getMaxEdge());
            if (outcome == ImagePreviewOutcome.RENDERED) {
                return attach(version, target);
            }
            if (outcome != null && outcome.isPermanentFailure()) {
                return markUnavailable(version, "ImageMagick: " + outcome);
            }
            log.info("AF C2: preview versionId={} tạm hoãn ({}) — janitor thử lại", version.getId(), outcome);
            return Result.RETRY_LATER;
        } catch (IOException | RuntimeException e) {
            // R2/đĩa lỗi là chuyện của hạ tầng, không phải của ảnh — không kết luận vĩnh viễn.
            log.warn("AF C2: preview versionId={} lỗi tạm — janitor thử lại: {}", version.getId(), e.toString());
            return Result.RETRY_LATER;
        } finally {
            deleteQuietly(source);
            deleteQuietly(target);
        }
    }

    private Result attach(ReviewVersion version, Path rendered) {
        String key = previewKeyFor(version);
        r2Storage.putObject(key, rendered, PREVIEW_CONTENT_TYPE);
        if (versionRepository.casPreviewReady(version.getId(), key) == 1) {
            log.info("AF C2: preview sẵn sàng versionId={} key={}", version.getId(), key);
            return Result.READY;
        }
        // Thua CAS. Cùng key theo versionId nên lượt thắng đã trỏ đúng object này ⇒ giữ. Hàng đã bị purge, hoặc lượt khác kết
        // luận "không sinh được" ⇒ object vừa ghi không ai trỏ tới ⇒ xoá, không để tính tiền.
        boolean referenced = versionRepository.findById(version.getId())
                .map(fresh -> key.equals(fresh.getPreviewKey()))
                .orElse(false);
        if (!referenced) {
            r2Storage.deleteObject(key);
        }
        return Result.SKIPPED;
    }

    private Result markUnavailable(ReviewVersion version, String reason) {
        if (versionRepository.casPreviewFailed(version.getId(), LocalDateTime.now(clock)) == 1) {
            log.warn("AF C2: không sinh được preview versionId={} — khách tắt tải sẽ nhận 1342 ({})", version.getId(), reason);
            return Result.UNAVAILABLE;
        }
        return Result.SKIPPED;
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.debug("AF C2: không xoá được file tạm {}", path, e);
        }
    }
}
