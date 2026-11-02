package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewMediaKind;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/**
 * F08 B6 — nội dung của một link chia sẻ, cho trang {@code /r/[slug]} dựng board.
 *
 * <p><b>Đây là DTO có danh sách trường bị cắt ngắn một cách CỐ Ý, không phải vì lười.</b> Người đọc
 * response này là internet ẩn danh: bất cứ ai có slug. Bốn nhóm trường của {@code ReviewVersion}
 * KHÔNG có mặt ở đây, mỗi nhóm một lý do:
 *
 * <ul>
 *   <li><b>{@code muxPlaybackId}</b> — chìa khoá phát video. Nó không đủ để xem một mình (asset ký
 *       {@code signed}, cần vé), nhưng phát nó ra ở đây là bỏ đi một lớp phòng thủ miễn phí: khách
 *       không cần biết nó, họ xin vé qua E1 và vé đã mang playbackId về rồi.</li>
 *   <li><b>{@code muxAssetId}, {@code r2Key}, {@code thumbnailKey}</b> — định danh nội bộ ở kho lưu
 *       trữ. Không có ích gì cho client, và là bản đồ hạ tầng cho người khác.</li>
 *   <li><b>{@code uploaderId}</b> — id NHÂN VIÊN. Khách không cần biết ai trong công ty đã up file,
 *       và một id người dùng thật lọt ra ngoài là nguyên liệu cho mọi trò dò tiếp theo.</li>
 *   <li><b>{@code errorMessage}</b> — thông điệp lỗi của Mux, ngôn ngữ nội bộ.</li>
 * </ul>
 *
 * <p>Cũng KHÔNG có {@code ReviewAsset.statusId}: cột đó chứa <i>chuỗi status của Task</i> (từ vựng
 * nội bộ, tiếng Việt, vd {@code "Hoàn tất"}). Thứ khách cần biết là {@link ReviewState} của từng bản
 * — đó mới là khái niệm của trang {@code /r/}, và nó đã có sẵn ở dưới.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ShareContentResponse {

    private boolean allowComments;
    /** Whether a download can happen on this link at all right now (VX-R02: the agency's policy, for a task's link). */
    private boolean allowDownload;
    /**
     * VX-R02 — why, in the client's words: {@code ALWAYS} (anything they can see), {@code AFTER_APPROVAL} (once they
     * approve that version), {@code GRANTED} (the team opened this task), {@code OFF} (no downloads here).
     */
    private String downloadRule;
    private boolean showAllVersions;

    private List<Asset> assets;

    /**
     * Spec v2 §7.2 T2 step 4 / §12 — when the client's notes on this board will reach the team by themselves (UTC): the
     * earliest {@link Asset#getReopensAt} of the board. Null when T2 is not in effect for the agency or nothing the
     * client wrote is waiting (no comment on the cut sent to them since it was sent, or they already decided). The page
     * reads it as "Your notes will be sent to the team at 14:35. Press Request changes to send now."
     */
    private Instant reopensAt;

    /**
     * OC F1 (BG6, Q-OC-20 = a) — agency sở hữu link: đúng các giá trị cổng khách đã trả ({@code PortalAppearanceView})
     * cộng {@code hideProductMark}. Chỉ có ở đây, sau cổng; {@link ShareGateResponse} không mang gì của agency (D-OC-5).
     */
    private Brand brand;

    /**
     * @param showAgencyBranding lựa chọn của agency ở cài đặt cổng khách: hiện logo + tên hay dấu trung tính
     * @param hideProductMark    true ⇒ không có "Sent via / Powered by HustlyTasker" nào trên trang, và dấu trung tính
     *                           không được là logo HustlyTasker
     */
    public record Brand(String agencyName, String logoUrl, String accent, boolean showAgencyBranding,
                        boolean hideProductMark) {
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Asset {
        private String id;
        private String name;
        private ReviewMediaKind mediaKind;
        /** Bản đang là HEAD — client dùng để biết bản nào là "bản hiện tại" khi có nhiều bản. */
        private String currentVersionId;
        private List<Version> versions;
        /**
         * Velox client review (2026-09-20): the task's title and its project's (client/campaign) name — the header reads
         * "September campaign / Campaign main video" rather than a file name. Both are the client's own words (the portal
         * already shows them); null when the asset isn't attached to a task.
         */
        private String taskTitle;
        private String projectName;
        /** T2 — when this cut's task reopens after the client's comments (UTC), or null; see {@link ShareContentResponse#reopensAt}. */
        private Instant reopensAt;

        public static Asset fromEntity(ReviewAsset asset, List<Version> versions, String taskTitle, String projectName) {
            return Asset.builder()
                    .id(asset.getId())
                    .name(asset.getName())
                    .mediaKind(asset.getMediaKind())
                    .currentVersionId(asset.getCurrentVersionId())
                    .versions(versions)
                    .taskTitle(taskTitle)
                    .projectName(projectName)
                    .build();
        }
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Version {
        private String id;
        private Integer versionNumber;
        private String fileName;
        private ReviewMediaKind mediaKind;
        /** Có xin được vé xem không — client ẩn nút play khi chưa {@code READY}. */
        private ReviewPipelineStatus pipelineStatus;
        private ReviewState reviewState;
        private Integer durationMs;
        private Integer width;
        private Integer height;
        /** Tốc độ khung hình Mux báo về, để bước từng frame đúng theo bản này; null tới khi READY và với ảnh/PDF. */
        private Integer fpsNumerator;
        private Integer fpsDenominator;
        /** May this guest download this version now: the server's whole answer, a decision in the portal included. */
        private boolean canDownload;
        private LocalDateTime readyAt;

        public static Version fromEntity(ReviewVersion v) {
            return Version.builder()
                    .id(v.getId())
                    .versionNumber(v.getVersionNumber())
                    .fileName(v.getFileName())
                    .mediaKind(v.getMediaKind())
                    .pipelineStatus(v.getPipelineStatus())
                    .reviewState(v.getReviewState())
                    .durationMs(v.getDurationMs())
                    .width(v.getWidth())
                    .height(v.getHeight())
                    .fpsNumerator(v.getFpsNumerator())
                    .fpsDenominator(v.getFpsDenominator())
                    .readyAt(v.getReadyAt())
                    .build();
        }
    }
}
