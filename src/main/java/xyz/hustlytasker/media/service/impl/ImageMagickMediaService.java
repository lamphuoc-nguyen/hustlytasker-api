package xyz.hustlytasker.media.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.media.MediaProperties;
import xyz.hustlytasker.media.service.ImagePreviewOutcome;
import xyz.hustlytasker.media.service.ImageVariant;
import xyz.hustlytasker.media.service.MediaService;
import xyz.hustlytasker.media.service.PublicImageStorage;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * P8 Giai đoạn F — bản cài đặt {@link MediaService} dùng ImageMagick.
 *
 * <h2>⚠️ Vì sao ImageMagick chứ không phải {@code cwebp} trần</h2>
 * Phương án đã chốt là "công cụ native trên Alpine" và lựa chọn đầu tiên nhắc tới là
 * {@code libwebp-tools}. Khi đi vào chi tiết thì <b>{@code cwebp} một mình không đủ</b>, và thiếu
 * đúng hai thứ là hành vi quan sát được:
 * <ul>
 *   <li><b>Tự xoay theo EXIF.</b> {@code cwebp} không đọc tag Orientation. Hệ cũ gọi
 *       {@code .rotate()} TRƯỚC {@code .resize()} và ghi hẳn một khối chú thích rằng thiếu nó thì
 *       ảnh chân dung chụp bằng điện thoại (EXIF Orientation=6) ra <i>"avatar nằm nghiêng"</i>
 *       ({@code upload-actions.ts:40-46}). Đó là lỗi người dùng nhìn thấy ngay.</li>
 *   <li><b>Cắt kiểu {@code cover} canh giữa.</b> {@code cwebp -resize} chỉ co giãn, không cắt —
 *       nên avatar/logo/banner sẽ méo thay vì được cắt cho vừa khung.</li>
 * </ul>
 * ImageMagick làm cả hai trong đúng một lệnh và vẫn là "công cụ native trên Alpine" như đã chốt:
 * {@code apk add --no-cache imagemagick imagemagick-webp}. Ghi ra đây vì đây là chỗ bản cài đặt
 * <b>lệch khỏi câu chữ</b> của quyết định để giữ đúng <b>ý định</b> của nó.
 *
 * <h2>Ánh xạ tham số sang ImageMagick</h2>
 * <pre>
 *   sharp .rotate()                       → -auto-orient
 *   fit: cover, position: center          → -resize {W}x{H}^ -gravity center -extent {W}x{H}
 *   fit: inside, withoutEnlargement       → -resize {W}x{H}\\&gt;
 *   .webp({ quality: q })                 → -quality {q}
 *   .webp({ lossless: true })             → -define webp:lossless=true
 *   failOn: 'none' (khoan dung metadata)  → -limit thread 1 + bỏ qua cảnh báo trên stderr
 * </pre>
 *
 * <p>⚠️ {@code -resize 512x512^} (dấu mũ) là "lấp đầy khung rồi cắt", KHÁC hẳn
 * {@code -resize 512x512} (thu vừa khung, có thể để lại viền). Nhầm hai cái này cho ra ảnh đúng kích
 * thước file nhưng sai bố cục, và không test nào về kích thước bắt được.
 */
@Slf4j
@Service
public class ImageMagickMediaService implements MediaService {

    /**
     * Whitelist MIME, nguyên văn hệ cũ ({@code upload-actions.ts:33}, thông điệp nhắc
     * <i>"JPG/PNG/WebP/HEIC/AVIF"</i>).
     *
     * <p>⚠️ Hệ cũ CHẤP NHẬN file có {@code type} rỗng ({@code if (file.type && ...)}) vì một số
     * trình duyệt và thao tác kéo-thả không đặt content type, và để {@code sharp} tự từ chối nếu
     * không parse được. Giữ nguyên sự khoan dung đó — siết lại sẽ chặn những lượt tải lên đang
     * thành công hôm nay (§1.1).
     */
    private static final Set<String> ALLOWED_MIME = Set.of(
            "image/jpeg", "image/jpg", "image/png", "image/webp", "image/heic", "image/heif", "image/avif");

    private final MediaProperties properties;
    private final PublicImageStorage storage;
    private final Semaphore processingSlots;

    public ImageMagickMediaService(MediaProperties properties, PublicImageStorage storage) {
        this.properties = properties;
        this.storage = storage;
        this.processingSlots = new Semaphore(Math.max(1, properties.getMaxConcurrentProcessing()));
    }

    @Override
    public String storeImage(ImageVariant variant, String ownerId, MultipartFile file) {
        byte[] source = validateAndRead(variant, file);
        byte[] webp = toWebp(variant, source);

        // msg#9 — `{prefix}-{ownerId}-{timestamp}.webp`. Timestamp làm tên luôn mới, nên URL cũ
        // không bị cache đè: đổi avatar là thấy ngay, không phải chờ CDN hết hạn.
        String key = variant.filenamePrefix() + "-" + ownerId + "-" + System.currentTimeMillis() + ".webp";
        return storage.putPublicImage(key, webp, "image/webp");
    }

    /** Ba cổng rẻ tiền, chạy TRƯỚC khi decode một điểm ảnh nào. */
    private byte[] validateAndRead(ImageVariant variant, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new AppException(ErrorCode.IMAGE_INVALID_OR_TOO_LARGE);
        }
        String contentType = file.getContentType();
        if (contentType != null && !contentType.isBlank()
                && !ALLOWED_MIME.contains(contentType.toLowerCase(Locale.ROOT))) {
            throw new AppException(ErrorCode.IMAGE_INVALID_OR_TOO_LARGE);
        }
        // Trần RIÊNG cho từng biến thể (4/5/10 MB) — KHÔNG phải trần multipart chung. Trần chung
        // của Spring là 10 MB (biến thể lớn nhất); cổng này mới là cái áp đúng con số hệ cũ.
        if (file.getSize() > variant.maxBytes()) {
            throw new AppException(ErrorCode.IMAGE_INVALID_OR_TOO_LARGE);
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new AppException(ErrorCode.IMAGE_PROCESSING_FAILED);
        }
        rejectDecompressionBomb(bytes);
        return bytes;
    }

    /**
     * Đọc KÍCH THƯỚC từ header rồi từ chối, KHÔNG decode.
     *
     * <p>Đây là lớp mà trần dung lượng không thay thế được: một JPEG 8 MB hợp lệ có thể khai báo
     * 30000×30000, và bitmap thô của nó là ~3,6 GB — quá RAM của VPS 2 GB nhiều lần. Cổng này đọc
     * vài chục byte đầu, không cấp phát ảnh.
     *
     * <p>⚠️ {@code ImageIO} không đọc được header của HEIC/AVIF/WebP nếu thiếu plugin. Nhánh "không
     * đọc được kích thước" vì thế <b>đi tiếp</b> chứ không từ chối — ImageMagick sẽ tự xử lý và
     * timeout của tiến trình là lưới an toàn cuối. Từ chối ở đây sẽ chặn nhầm đúng những định dạng
     * whitelist cho phép.
     */
    private void rejectDecompressionBomb(byte[] bytes) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (in == null) {
                return;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in);
                long pixels = (long) reader.getWidth(0) * reader.getHeight(0);
                if (pixels > properties.getMaxPixels()) {
                    log.warn("media.rejected_oversize pixels={} limit={}", pixels, properties.getMaxPixels());
                    throw new AppException(ErrorCode.IMAGE_INVALID_OR_TOO_LARGE);
                }
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            // Không đọc được header ⇒ đi tiếp, xem javadoc.
            log.debug("media.header_unreadable, để ImageMagick tự quyết: {}", e.getMessage());
        }
    }

    /** Gọi ImageMagick qua file tạm. Semaphore giữ số lượt song song trong tầm RAM của VPS. */
    private byte[] toWebp(ImageVariant variant, byte[] source) {
        boolean acquired;
        try {
            acquired = processingSlots.tryAcquire(properties.getProcessTimeoutSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AppException(ErrorCode.IMAGE_PROCESSING_FAILED);
        }
        if (!acquired) {
            // Hàng đợi quá dài — trả 429 chứ không để request treo tới timeout của proxy.
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        Path input = null;
        Path output = null;
        Path processLog = null;
        try {
            input = Files.createTempFile("media-in-", ".bin");
            output = Files.createTempFile("media-out-", ".webp");
            processLog = Files.createTempFile("media-log-", ".txt");
            Files.write(input, source);

            List<String> command = buildCommand(variant, input, output);
            // OC C6 (N53): output ra FILE như renderPreview. Trước đây readAllBytes() trên stdout chặn tới khi tiến trình tự đóng
            // stream ⇒ waitFor(timeout) phía sau không bao giờ cắt được một ImageMagick treo, request + slot xử lý treo theo.
            Process process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .redirectOutput(processLog.toFile())
                    .start();
            if (!process.waitFor(properties.getProcessTimeoutSeconds(), TimeUnit.SECONDS)) {
                process.destroyForcibly();
                log.warn("media.imagemagick_timeout variant={}", variant);
                throw new AppException(ErrorCode.IMAGE_PROCESSING_FAILED);
            }
            String processOutput = new String(Files.readAllBytes(processLog));
            if (process.exitValue() != 0) {
                // Thông điệp hệ cũ: "Không xử lý được ảnh" — ảnh hỏng là chuyện bình thường của
                // người dùng, không phải lỗi hệ thống, nên KHÔNG để nó thành 500.
                log.warn("media.imagemagick_failed exit={} out={}", process.exitValue(), truncate(processOutput));
                throw new AppException(ErrorCode.IMAGE_PROCESSING_FAILED);
            }
            return Files.readAllBytes(output);
        } catch (IOException e) {
            log.warn("media.imagemagick_io_error", e);
            throw new AppException(ErrorCode.IMAGE_PROCESSING_FAILED);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AppException(ErrorCode.IMAGE_PROCESSING_FAILED);
        } finally {
            processingSlots.release();
            deleteQuietly(input);
            deleteQuietly(output);
            deleteQuietly(processLog);
        }
    }

    /**
     * Package-private CÓ CHỦ ĐÍCH, không phải sơ ý.
     *
     * <p>Đây là phần logic mà máy dev Windows <b>không chạy được</b> (không có ImageMagick) nhưng
     * lại là phần dễ sai nhất: nhầm {@code 512x512^} với {@code 512x512} cho ra ảnh đúng kích thước
     * file nhưng sai bố cục, và không test nào về kích thước bắt được. Nên danh sách tham số được
     * kiểm bằng unit test đọc trực tiếp method này, thay vì chỉ được kiểm gián tiếp qua một tiến
     * trình mà CI/dev không có.
     */
    List<String> buildCommand(ImageVariant variant, Path input, Path output) {
        String geometry = variant.width() + "x" + variant.height();
        List<String> command = new java.util.ArrayList<>(List.of(
                properties.getImageMagickBinary(),
                // Chỉ đọc FRAME ĐẦU của ảnh nhiều khung (GIF/HEIC burst); thiếu [0] thì một GIF
                // động cho ra hàng trăm file output và lệnh coi như hỏng.
                input.toAbsolutePath() + "[0]",
                // Phải đứng TRƯỚC -resize, đúng thứ tự hệ cũ ghi rõ là "critical".
                "-auto-orient"));

        if (variant.fit() == ImageVariant.Fit.COVER) {
            command.addAll(List.of("-resize", geometry + "^", "-gravity", "center", "-extent", geometry));
        } else {
            // Dấu '>' = chỉ thu nhỏ, không phóng to (withoutEnlargement của sharp).
            command.addAll(List.of("-resize", geometry + ">"));
        }

        command.addAll(List.of("-strip", "-quality", String.valueOf(variant.quality())));
        if (variant.lossless()) {
            command.addAll(List.of("-define", "webp:lossless=true"));
        }
        command.add("webp:" + output.toAbsolutePath());
        return command;
    }

    // ================================================================================ AF C2 — preview ảnh review

    /** Chất lượng webp của preview — số hệ cũ ({@code image-preview.ts:13}, {@code PREVIEW_QUALITY = 78}). */
    static final int PREVIEW_QUALITY = 78;

    @Override
    public ImagePreviewOutcome renderPreview(Path source, Path target, int maxEdge) {
        if (exceedsPixelCap(source)) {
            return ImagePreviewOutcome.TOO_LARGE;
        }
        boolean acquired;
        try {
            acquired = processingSlots.tryAcquire(properties.getProcessTimeoutSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ImagePreviewOutcome.BUSY;
        }
        if (!acquired) {
            return ImagePreviewOutcome.BUSY;
        }
        Path processLog = null;
        try {
            processLog = Files.createTempFile("media-preview-log-", ".txt");
            Process process;
            try {
                // Output ra FILE chứ không đọc stdout: readAllBytes() chặn tới khi tiến trình đóng stream, nên timeout của
                // waitFor() phía sau không bao giờ có tác dụng với một tiến trình treo.
                process = new ProcessBuilder(buildPreviewCommand(source, target, maxEdge))
                        .redirectErrorStream(true)
                        .redirectOutput(processLog.toFile())
                        .start();
            } catch (IOException e) {
                log.warn("media.preview_tool_unavailable binary={} error={}", properties.getImageMagickBinary(), e.getMessage());
                return ImagePreviewOutcome.TOOL_UNAVAILABLE;
            }
            if (!process.waitFor(properties.getProcessTimeoutSeconds(), TimeUnit.SECONDS)) {
                process.destroyForcibly();
                log.warn("media.preview_timeout seconds={}", properties.getProcessTimeoutSeconds());
                return ImagePreviewOutcome.UNPROCESSABLE;
            }
            if (process.exitValue() != 0 || !Files.exists(target) || Files.size(target) == 0) {
                log.warn("media.preview_failed exit={} out={}", process.exitValue(), truncate(Files.readString(processLog)));
                return ImagePreviewOutcome.UNPROCESSABLE;
            }
            return ImagePreviewOutcome.RENDERED;
        } catch (IOException e) {
            log.warn("media.preview_io_error", e);
            return ImagePreviewOutcome.UNPROCESSABLE;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ImagePreviewOutcome.BUSY;
        } finally {
            processingSlots.release();
            deleteQuietly(processLog);
        }
    }

    /** Như {@link #rejectDecompressionBomb} nhưng đọc header từ FILE — ảnh review có thể nặng hàng chục MB, không nạp vào heap. */
    private boolean exceedsPixelCap(Path source) {
        try (ImageInputStream in = ImageIO.createImageInputStream(source.toFile())) {
            if (in == null) {
                return false;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return false;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in);
                long pixels = (long) reader.getWidth(0) * reader.getHeight(0);
                if (pixels > properties.getMaxPixels()) {
                    log.warn("media.preview_rejected_oversize pixels={} limit={}", pixels, properties.getMaxPixels());
                    return true;
                }
                return false;
            } finally {
                reader.dispose();
            }
        } catch (IOException e) {
            // HEIC/AVIF không có plugin ImageIO ⇒ để ImageMagick tự quyết, timeout là lưới cuối (cùng lý do javadoc trên).
            return false;
        }
    }

    /**
     * Package-private cho unit test, cùng lý do {@link #buildCommand}. Khác lệnh avatar ở ba chỗ có chủ đích:
     * <ul>
     *   <li>{@code -limit memory/map/thread} TRƯỚC input: ảnh review 45 MP là chuyện thường; ImageMagick tràn ra cache đĩa
     *       thay vì chiếm RAM của VPS.</li>
     *   <li>{@code -define jpeg:size=} TRƯỚC input: libjpeg giải mã thẳng ở cỡ gấp đôi đích (DCT scaling) — JPEG 45 MP không
     *       bao giờ nở ra bitmap đủ cỡ.</li>
     *   <li>{@code fit inside} + {@code >} (không cắt, không phóng to) — số hệ cũ: 1600 cạnh dài, webp 78.</li>
     * </ul>
     */
    List<String> buildPreviewCommand(Path input, Path output, int maxEdge) {
        String edge = maxEdge + "x" + maxEdge;
        String decodeHint = (maxEdge * 2) + "x" + (maxEdge * 2);
        return List.of(
                properties.getImageMagickBinary(),
                "-limit", "memory", "256MiB",
                "-limit", "map", "512MiB",
                "-limit", "thread", "1",
                "-define", "jpeg:size=" + decodeHint,
                input.toAbsolutePath() + "[0]",
                "-auto-orient",
                "-resize", edge + ">",
                "-strip",
                "-quality", String.valueOf(PREVIEW_QUALITY),
                "webp:" + output.toAbsolutePath());
    }

    private void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.debug("media.temp_cleanup_failed path={}", path, e);
        }
    }

    private String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= 300 ? value : value.substring(0, 300);
    }
}
