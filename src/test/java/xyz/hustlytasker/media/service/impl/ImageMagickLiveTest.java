package xyz.hustlytasker.media.service.impl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import xyz.hustlytasker.media.MediaProperties;
import xyz.hustlytasker.media.service.ImagePreviewOutcome;
import xyz.hustlytasker.media.service.ImageVariant;
import xyz.hustlytasker.media.service.PublicImageStorage;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * <b>OC C9 (N52)</b> — ImageMagick THẬT. Mọi test khác chỉ kiểm tham số dòng lệnh ({@link ImageMagickMediaServiceTest}) hoặc
 * mock {@code MediaService}, vì máy dev Windows và CI không có ImageMagick — nên trước file này pipeline ảnh (avatar/QR/banner/
 * logo của P8 F, preview ảnh review của AF C2) chưa từng chạy thật lần nào, và delegate thiếu trong image Alpine (HEIC!) không
 * có cách nào lộ ra.
 *
 * <p>KHÔNG chạy trong suite thường — tắt trừ khi {@code IMAGEMAGICK_LIVE_TEST=true} (cùng khuôn {@code EmailServiceLiveTest}).
 * Chạy trên máy/container CÓ ImageMagick, cùng bản với image prod thì tốt nhất:
 * <pre>
 *   IMAGEMAGICK_LIVE_TEST=true [IMAGEMAGICK_BINARY=magick] [IMAGEMAGICK_LIVE_HEIC_SAMPLE=/path/anh-iphone.heic] \
 *     ./mvnw test -Dtest=ImageMagickLiveTest
 * </pre>
 * Riêng image prod: {@code docker run --rm --entrypoint magick <image> -list format} rồi đối chiếu {@link #REQUIRED_FORMATS}.
 */
@EnabledIfEnvironmentVariable(named = "IMAGEMAGICK_LIVE_TEST", matches = "true")
class ImageMagickLiveTest {

    /** Mọi định dạng mà allowlist avatar ({@code ALLOWED_MIME}) hoặc review ({@code ReviewMediaTypes}) nhận vào. */
    private static final List<String> REQUIRED_FORMATS =
            List.of("JPEG", "PNG", "GIF", "WEBP", "HEIC", "AVIF", "TIFF", "BMP");

    private static final String BINARY = System.getenv().getOrDefault("IMAGEMAGICK_BINARY", "magick");

    private final AtomicReference<byte[]> stored = new AtomicReference<>();
    private final PublicImageStorage capture = (key, bytes, contentType) -> {
        stored.set(bytes);
        return "https://live.test/" + key;
    };

    private ImageMagickMediaService service() {
        MediaProperties props = new MediaProperties();
        props.setImageMagickBinary(BINARY);
        return new ImageMagickMediaService(props, capture);
    }

    @Test
    void everyAllowlistedFormatHasAReadDelegate() throws Exception {
        Process process = new ProcessBuilder(BINARY, "-list", "format").redirectErrorStream(true).start();
        String listing = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "magick -list format không thoát");

        List<String> missing = new ArrayList<>();
        for (String format : REQUIRED_FORMATS) {
            boolean readable = listing.lines().map(String::trim).anyMatch(line -> {
                String[] cols = line.split("\\s+");
                return cols.length >= 3
                        && cols[0].replace("*", "").equalsIgnoreCase(format)
                        && cols[2].contains("r");
            });
            if (!readable) {
                missing.add(format);
            }
        }
        assertTrue(missing.isEmpty(), () -> "Thiếu delegate đọc cho " + missing + " — xem Dockerfile (imagemagick-heic/-jpeg/"
                + "-tiff). Toàn bộ danh sách:\n" + listing);
    }

    @Test
    void everyVariantTurnsAPngAndAJpegIntoWebp() throws Exception {
        for (ImageVariant variant : ImageVariant.values()) {
            for (String format : List.of("png", "jpg")) {
                stored.set(null);
                String contentType = format.equals("png") ? "image/png" : "image/jpeg";
                MockMultipartFile file = new MockMultipartFile("file", "live." + format, contentType, imageOf(format, 640, 480));
                service().storeImage(variant, "live-user", file);
                assertIsWebp(stored.get(), variant + " / " + format);
            }
        }
    }

    @Test
    void previewOfAReviewImageIsRendered(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("source.png");
        Files.write(source, imageOf("png", 2400, 1600));
        Path target = dir.resolve("preview.webp");

        assertEquals(ImagePreviewOutcome.RENDERED, service().renderPreview(source, target, 1600));
        assertIsWebp(Files.readAllBytes(target), "preview");
    }

    /** HEIC không dựng được bằng Java — cần một ảnh iPhone thật qua {@code IMAGEMAGICK_LIVE_HEIC_SAMPLE}. */
    @Test
    void anIphoneHeicBecomesAnAvatar() throws Exception {
        String sample = System.getenv("IMAGEMAGICK_LIVE_HEIC_SAMPLE");
        assumeTrue(sample != null && !sample.isBlank(), "đặt IMAGEMAGICK_LIVE_HEIC_SAMPLE để chạy ca HEIC");
        byte[] heic = Files.readAllBytes(Path.of(sample));
        MockMultipartFile file = new MockMultipartFile("file", "iphone.heic", "image/heic", heic);

        service().storeImage(ImageVariant.AVATAR, "live-user", file);
        assertIsWebp(stored.get(), "HEIC → avatar");
    }

    private static byte[] imageOf(String format, int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < width; x++) {
            image.setRGB(x, height / 2, 0xFF3366);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, format, out), "ImageIO không ghi được " + format);
        return out.toByteArray();
    }

    private static void assertIsWebp(byte[] bytes, String what) {
        assertTrue(bytes != null && bytes.length > 12, what + ": không có output");
        String riff = new String(bytes, 0, 4, StandardCharsets.US_ASCII);
        String webp = new String(bytes, 8, 4, StandardCharsets.US_ASCII);
        assertEquals("RIFFWEBP", (riff + webp).toUpperCase(Locale.ROOT), what + ": output không phải webp");
    }
}
