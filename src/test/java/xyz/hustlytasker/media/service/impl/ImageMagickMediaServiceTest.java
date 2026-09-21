package xyz.hustlytasker.media.service.impl;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.media.MediaProperties;
import xyz.hustlytasker.media.service.ImageVariant;
import xyz.hustlytasker.media.service.PublicImageStorage;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P8 Giai đoạn F — unit test cho phần {@link ImageMagickMediaService} chạy được <b>mà không cần
 * ImageMagick</b>: các cổng kiểm tra (chạy trước khi gọi tiến trình ngoài) và danh sách tham số
 * dòng lệnh.
 *
 * <h2>Vì sao tách ra khỏi test tích hợp</h2>
 * Máy dev Windows và CI hiện tại <b>không có</b> ImageMagick — nó chỉ tồn tại trong image Docker
 * ({@code apk add imagemagick imagemagick-webp}). Nếu để mọi thứ phụ thuộc vào tiến trình đó thì
 * toàn bộ Giai đoạn F sẽ không có test nào chạy được ở đây. Nên chia ba tầng:
 * <ol>
 *   <li><b>File này</b> — cổng kiểm tra + tham số dòng lệnh. Chạy ở mọi nơi.</li>
 *   <li>{@code ProfileImageUploadIntegrationTest} — guard/IDOR/wiring HTTP, với {@code MediaService}
 *       bị mock. Chạy ở mọi nơi.</li>
 *   <li>{@code ImageMagickLiveTest} — pipeline thật, <b>env-gated</b> như {@code EmailServiceLiveTest}.</li>
 * </ol>
 *
 * <p>⚠️ Tầng 1 là tầng quan trọng nhất một cách nghịch lý: nó kiểm đúng thứ mà tầng 3 <b>không chạy
 * ở đây</b>. Nhầm {@code 512x512^} thành {@code 512x512} cho ra ảnh đúng kích thước file nhưng sai
 * bố cục — không có gì khác trong bộ test bắt được điều đó.
 */
class ImageMagickMediaServiceTest {

    /** Kho giả tối giản — test ở tầng này không bao giờ chạy tới bước ghi. */
    private static final PublicImageStorage NOOP_STORAGE = (key, bytes, contentType) -> "https://x/" + key;

    private ImageMagickMediaService service(long maxPixels) {
        MediaProperties props = new MediaProperties();
        props.setMaxPixels(maxPixels);
        props.setImageMagickBinary("magick");
        return new ImageMagickMediaService(props, NOOP_STORAGE);
    }

    private byte[] pngOf(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    // ─────────────────────────────────────────── cổng kiểm tra

    @Test
    void rejectsDisallowedContentType() {
        MockMultipartFile file = new MockMultipartFile("file", "x.svg", "image/svg+xml", new byte[]{1, 2, 3});
        AppException ex = assertThrows(AppException.class,
                () -> service(50_000_000L).storeImage(ImageVariant.AVATAR, "u1", file));
        assertEquals(ErrorCode.IMAGE_INVALID_OR_TOO_LARGE, ex.getErrorCode());
    }

    /**
     * ⚠️ Ghim sự KHOAN DUNG của hệ cũ: content type rỗng vẫn được nhận
     * ({@code upload-actions.ts:33} kiểm {@code if (file.type && ...)}), vì kéo-thả ở một số trình
     * duyệt không đặt type. Siết lại sẽ chặn những lượt tải lên đang thành công hôm nay.
     */
    @Test
    void acceptsEmptyContentType_becauseLegacyDid() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "x.png", "", pngOf(10, 10));
        // Đi qua được cổng MIME và cổng kích thước ⇒ chỉ hỏng khi gọi ImageMagick (không có ở đây).
        AppException ex = assertThrows(AppException.class,
                () -> service(50_000_000L).storeImage(ImageVariant.AVATAR, "u1", file));
        assertEquals(ErrorCode.IMAGE_PROCESSING_FAILED, ex.getErrorCode(),
                "phai qua duoc cong MIME roi moi hong o buoc xu ly");
    }

    /** Trần dung lượng là RIÊNG cho từng biến thể, không phải một con số chung. */
    @Test
    void appliesPerVariantSizeLimit_notOneSharedLimit() {
        byte[] fiveMb = new byte[5 * 1024 * 1024 + 1];
        MockMultipartFile file = new MockMultipartFile("file", "x.png", "image/png", fiveMb);

        // PAYMENT_QR trần 4MB ⇒ chặn. PROFILE_LOGO trần 5MB ⇒ cũng chặn (vừa vượt).
        assertEquals(ErrorCode.IMAGE_INVALID_OR_TOO_LARGE,
                assertThrows(AppException.class,
                        () -> service(50_000_000L).storeImage(ImageVariant.PAYMENT_QR, "u1", file)).getErrorCode());
        assertEquals(ErrorCode.IMAGE_INVALID_OR_TOO_LARGE,
                assertThrows(AppException.class,
                        () -> service(50_000_000L).storeImage(ImageVariant.PROFILE_LOGO, "u1", file)).getErrorCode());

        // AVATAR trần 10MB ⇒ QUA cổng dung lượng, chỉ hỏng ở bước xử lý.
        assertEquals(ErrorCode.IMAGE_PROCESSING_FAILED,
                assertThrows(AppException.class,
                        () -> service(50_000_000L).storeImage(ImageVariant.AVATAR, "u1", file)).getErrorCode(),
                "5MB nam duoi tran 10MB cua avatar nen phai qua cong dung luong");
    }

    /**
     * Lớp bảo vệ mà trần dung lượng KHÔNG thay thế được (quyết định "cap dimensions"): ảnh khai báo
     * số điểm ảnh khổng lồ bị chặn TRƯỚC khi decode. Ở đây dùng trần giả 100 px cho gọn; ở
     * production là 50 MP.
     */
    @Test
    void rejectsDecompressionBomb_beforeDecoding() throws Exception {
        byte[] png = pngOf(200, 200);   // 40.000 điểm ảnh
        MockMultipartFile file = new MockMultipartFile("file", "big.png", "image/png", png);

        AppException ex = assertThrows(AppException.class,
                () -> service(100L).storeImage(ImageVariant.AVATAR, "u1", file));
        assertEquals(ErrorCode.IMAGE_INVALID_OR_TOO_LARGE, ex.getErrorCode());
    }

    @Test
    void allowsImageUnderThePixelCap() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "ok.png", "image/png", pngOf(10, 10));
        assertEquals(ErrorCode.IMAGE_PROCESSING_FAILED,
                assertThrows(AppException.class,
                        () -> service(50_000_000L).storeImage(ImageVariant.AVATAR, "u1", file)).getErrorCode(),
                "duoi tran diem anh thi phai di tiep toi buoc xu ly");
    }

    @Test
    void rejectsEmptyFile() {
        MockMultipartFile file = new MockMultipartFile("file", "x.png", "image/png", new byte[0]);
        assertEquals(ErrorCode.IMAGE_INVALID_OR_TOO_LARGE,
                assertThrows(AppException.class,
                        () -> service(50_000_000L).storeImage(ImageVariant.AVATAR, "u1", file)).getErrorCode());
    }

    // ─────────────────────────────────────────── tham số dòng lệnh

    /**
     * ⚠️ Test quan trọng nhất file này. Nó kiểm đúng phần <b>không chạy được ở đây</b>, và dấu
     * {@code ^} là ký tự phân biệt "cắt cho vừa khung" với "thu vừa khung rồi để viền".
     */
    @Test
    void buildsCoverCropCommand_withCaretAndExtent() {
        List<String> command = service(50_000_000L).buildCommand(
                ImageVariant.AVATAR, Path.of("/tmp/in"), Path.of("/tmp/out"));

        assertTrue(command.contains("-auto-orient"), "phai tu xoay theo EXIF");
        int resizeIndex = command.indexOf("-resize");
        assertTrue(resizeIndex > command.indexOf("-auto-orient"),
                "-auto-orient PHAI dung truoc -resize (he cu ghi ro day la 'critical')");
        assertEquals("512x512^", command.get(resizeIndex + 1), "dau ^ = lap day khung roi cat");
        assertTrue(command.contains("-gravity"));
        assertTrue(command.contains("center"));
        assertEquals("512x512", command.get(command.indexOf("-extent") + 1));
        assertEquals("85", command.get(command.indexOf("-quality") + 1));
        assertTrue(command.get(command.size() - 1).startsWith("webp:"), "output phai la webp");
        assertTrue(command.get(1).endsWith("[0]"), "chi doc frame dau cua anh nhieu khung");
    }

    /** QR dùng {@code inside} + {@code lossless} — hai khác biệt có lý do, xem ImageVariant. */
    @Test
    void buildsInsideFitCommand_forPaymentQr_withLossless() {
        List<String> command = service(50_000_000L).buildCommand(
                ImageVariant.PAYMENT_QR, Path.of("/tmp/in"), Path.of("/tmp/out"));

        assertEquals("800x800>", command.get(command.indexOf("-resize") + 1),
                "dau > = chi thu nho, khong phong to (withoutEnlargement)");
        assertTrue(!command.contains("-extent"), "fit inside KHONG duoc cat");
        assertEquals("90", command.get(command.indexOf("-quality") + 1));
        assertTrue(command.contains("webp:lossless=true"), "QR phai lossless de con quet duoc");
    }

    /** Banner là ảnh CHỮ NHẬT — ép vuông sẽ méo mọi banner đang có. */
    @Test
    void buildsRectangularCommand_forBanner() {
        List<String> command = service(50_000_000L).buildCommand(
                ImageVariant.PROFILE_BANNER, Path.of("/tmp/in"), Path.of("/tmp/out"));
        assertEquals("1500x500^", command.get(command.indexOf("-resize") + 1));
        assertEquals("1500x500", command.get(command.indexOf("-extent") + 1));
    }

    // ─────────────────────────────────────────── preview ảnh review (AF C2, N45 (2))

    /** Số hệ cũ (1600 cạnh dài, không phóng to, webp 78) + hai giới hạn bộ nhớ phải đứng TRƯỚC input mới áp cho bước đọc ảnh. */
    @Test
    void buildsPreviewCommand_insideFitWithoutEnlargement_andMemoryLimitsBeforeInput() {
        List<String> command = service(50_000_000L).buildPreviewCommand(Path.of("/tmp/in"), Path.of("/tmp/out"), 1600);

        int input = -1;
        for (int i = 0; i < command.size(); i++) {
            if (command.get(i).endsWith("[0]")) {
                input = i;
            }
        }
        assertTrue(input > 0, "chi doc frame dau");
        assertTrue(command.indexOf("-limit") > 0 && command.indexOf("-limit") < input, "-limit phai dung truoc input");
        assertTrue(command.indexOf("jpeg:size=3200x3200") > 0 && command.indexOf("jpeg:size=3200x3200") < input,
                "goi y giai ma JPEG phai dung truoc input moi co tac dung");
        assertTrue(command.indexOf("-auto-orient") > input && command.indexOf("-auto-orient") < command.indexOf("-resize"));
        assertEquals("1600x1600>", command.get(command.indexOf("-resize") + 1), "fit inside, khong phong to");
        assertTrue(!command.contains("-extent") && !command.contains("-gravity"), "preview KHONG duoc cat");
        assertTrue(command.contains("-strip"), "bo EXIF (ke ca GPS) truoc khi dua khach");
        assertEquals("78", command.get(command.indexOf("-quality") + 1));
        assertTrue(command.get(command.size() - 1).startsWith("webp:"));
    }

    @Test
    void previewRejectsAPixelBombFromTheFileHeader_beforeCallingImageMagick(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        Path source = dir.resolve("big.png");
        java.nio.file.Files.write(source, pngOf(200, 200));
        assertEquals(xyz.hustlytasker.media.service.ImagePreviewOutcome.TOO_LARGE,
                service(100L).renderPreview(source, dir.resolve("out.webp"), 1600));
    }

    /** Thiếu binary là lỗi TẠM (janitor thử lại sau khi image được sửa), không được kết luận ảnh "không xem trước được". */
    @Test
    void previewWithoutImageMagickIsATransientFailure(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        Path source = dir.resolve("ok.png");
        java.nio.file.Files.write(source, pngOf(10, 10));
        MediaProperties props = new MediaProperties();
        props.setImageMagickBinary("magick-missing-" + java.util.UUID.randomUUID());
        xyz.hustlytasker.media.service.ImagePreviewOutcome outcome =
                new ImageMagickMediaService(props, NOOP_STORAGE).renderPreview(source, dir.resolve("out.webp"), 1600);
        assertEquals(xyz.hustlytasker.media.service.ImagePreviewOutcome.TOOL_UNAVAILABLE, outcome);
        assertTrue(!outcome.isPermanentFailure());
    }

    /** Bốn biến thể có bốn bộ tham số KHÁC nhau — ghim để không ai "thống nhất" chúng lại. */
    /**
     * OC C6 (N53): timeout của {@code storeImage} phải có tác dụng với một ImageMagick TREO. Trước bản vá stdout được
     * {@code readAllBytes()} TRƯỚC {@code waitFor(timeout)} ⇒ đọc chặn tới khi tiến trình tự thoát, timeout vô hiệu, request
     * (và một slot xử lý) treo theo tiến trình. Binary giả: script ngủ 30 giây mà vẫn giữ stdout.
     */
    @Test
    void storeImageGivesUpOnAHungImageMagickWithinTheTimeout(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        boolean windows = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win");
        Path script = dir.resolve(windows ? "hang.cmd" : "hang.sh");
        java.nio.file.Files.writeString(script, windows
                ? "@ping -n 31 127.0.0.1\r\n"
                : "#!/bin/sh\nsleep 30\n");
        if (!windows) {
            assertTrue(script.toFile().setExecutable(true));
        }
        MediaProperties props = new MediaProperties();
        props.setImageMagickBinary(script.toString());
        props.setProcessTimeoutSeconds(1);
        ImageMagickMediaService hung = new ImageMagickMediaService(props, NOOP_STORAGE);
        MockMultipartFile file = new MockMultipartFile("file", "ok.png", "image/png", pngOf(10, 10));

        AppException thrown = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(10),
                () -> assertThrows(AppException.class, () -> hung.storeImage(ImageVariant.AVATAR, "u1", file)));
        assertEquals(ErrorCode.IMAGE_PROCESSING_FAILED, thrown.getErrorCode());
    }

    @Test
    void theFourVariantsHaveGenuinelyDifferentSpecs() {
        assertEquals(10L * 1024 * 1024, ImageVariant.AVATAR.maxBytes());
        assertEquals(4L * 1024 * 1024, ImageVariant.PAYMENT_QR.maxBytes());
        assertEquals(5L * 1024 * 1024, ImageVariant.PROFILE_LOGO.maxBytes());
        assertEquals(1500, ImageVariant.PROFILE_BANNER.width());
        assertEquals(500, ImageVariant.PROFILE_BANNER.height());
        assertEquals(ImageVariant.Fit.INSIDE, ImageVariant.PAYMENT_QR.fit());
        assertEquals(ImageVariant.Fit.COVER, ImageVariant.AVATAR.fit());
        assertTrue(ImageVariant.PAYMENT_QR.lossless());
        assertTrue(!ImageVariant.AVATAR.lossless());
    }
}
