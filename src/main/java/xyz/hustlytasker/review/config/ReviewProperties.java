package xyz.hustlytasker.review.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Toàn bộ cấu hình F06, bind từ khối {@code app.review.*} (application.yml / -local / -prod).
 *
 * <p>Dự án ở các feature trước dùng {@code @Value} rải rác; ở đây là 17 khoá nên gom lại thành một
 * đối tượng — vẫn là component thường của module {@code review}, không đụng gì tới cấu hình toàn cục.
 *
 * <p><b>Không validate ở đây.</b> Việc "thiếu credential thì fail" thuộc về đúng bean cần credential
 * ({@code R2StorageImpl}/{@code MuxServiceImpl}) — vì khi {@code mock=true} thì credential rỗng là
 * hoàn toàn hợp lệ, và một {@code @Validated} ở tầng này sẽ chặn cả đường chạy giả.
 */
@Component
@ConfigurationProperties(prefix = "app.review")
@Getter
@Setter
public class ReviewProperties {

    /** true ⇒ FakeR2Storage + FakeMuxService. Xem javadoc 2 impl thật để biết vì sao không có trạng thái thứ ba. */
    private boolean mock = false;

    // F07 C2 (#30/#31): domain của portal khách /r/[slug]. KHÔNG có config "frontend URL" nào tồn tại
    // trong dự án trước F07 — đây là khoá đầu tiên. Task.productLink lưu link TUYỆT ĐỐI (đúng khuôn
    // mọi productLink khác của F04, thường là link Frame.io) nên cần domain đầy đủ, không chỉ path.
    private String clientPortalBaseUrl = "http://localhost:3000";

    private Upload upload = new Upload();
    private R2 r2 = new R2();
    private Mux mux = new Mux();
    private Share share = new Share();
    private Webhook webhook = new Webhook();
    private Purge purge = new Purge();
    private Preview preview = new Preview();

    /**
     * AF C2/C4 (OPEN_ITEMS N45 (2), Q-AF-4 = (a)) — preview ảnh cho link khách tắt tải. Mọi con số là chính sách vận hành nên
     * cấu hình được (cùng lý do {@link Webhook}).
     */
    @Getter
    @Setter
    public static class Preview {
        /** Nguồn nặng hơn ngần này ⇒ kết luận vĩnh viễn "không xem trước được" (khách nhận 1342). Số hệ cũ: IMAGE_MAX_BYTES 100 MB. */
        private long maxSourceBytes = 100L * 1024 * 1024;
        /** Cạnh dài tối đa của preview — số hệ cũ ({@code PREVIEW_MAX_DIM}). */
        private int maxEdge = 1600;
        /** Trần hàng đợi của executor preview (1 thread). Tràn ⇒ bỏ lượt nộp, janitor nhặt lại — trạng thái thật nằm ở cột DB. */
        private int queueCapacity = 500;
        /** Số ứng viên tối đa janitor nộp mỗi lượt 10 phút. */
        private int janitorBatchSize = 100;
        /** Ảnh READY chưa đủ ngần này phút thì janitor bỏ qua — lượt nộp lúc complete có thể đang chạy. */
        private int janitorMinAgeMinutes = 5;
    }

    @Getter
    @Setter
    public static class Upload {
        /** 32MB. Trần kỹ thuật của R2/S3: tối thiểu 5MB/part (trừ part cuối), tối đa 5GB/part, 10.000 part. */
        private int partSizeBytes = 33_554_432;
        /** Cửa sổ sống của UploadSession và của presigned PUT URL. */
        private int sessionTtlHours = 24;
        /** Version kẹt ở UPLOADED quá ngần này phút ⇒ janitor F2 đánh FAILED (edge7). */
        private int stuckUploadedMinutes = 60;
        /**
         * Version ở PROCESSING quá ngần này phút ⇒ janitor F3 tự đi hỏi Mux (KHÔNG đánh FAILED).
         *
         * <p>Để ngắn được vì hỏi nhầm không tốn gì: asset còn {@code preparing} thì F3 chỉ ghi log
         * rồi chờ lượt sau. Ngưỡng này là "sau bao lâu thì ta nghi ngờ webhook đã lạc", không phải
         * "sau bao lâu thì video coi như hỏng" — không có ngưỡng thứ hai đó, và cố ý không có.
         */
        private int stuckProcessingMinutes = 15;
        /**
         * OC C1 (N51 · Q-OC-9): version FAILED quá ngần này ngày (tính từ lúc hỏng — {@code casFailed} ghi {@code updatedAt})
         * ⇒ janitor xoá mềm + {@code deleteObject}. 7 ngày: khách còn thấy bản hỏng để up lại; hạn mức thì đã trả ngay lúc FAILED.
         */
        private int failedRetentionDays = 7;
        /** Trần một lượt quét FAILED — một lượt không nạp cả bảng. */
        private int failedSweepBatchSize = 200;
    }

    @Getter
    @Setter
    public static class R2 {
        private String accountId = "";
        private String accessKeyId = "";
        private String secretAccessKey = "";
        private String bucket = "hustly-review";
        /** TTL của presigned GET đưa cho Mux kéo file về (sequence #35 ghi 24h). */
        private int ingestUrlTtlHours = 24;
    }

    @Getter
    @Setter
    public static class Mux {
        private String tokenId = "";
        private String tokenSecret = "";
        private String webhookSecret = "";
        private String signingKeyId = "";
        /** PEM của RSA private key, base64 — đúng định dạng Mux phát ra khi tạo signing key. */
        private String signingPrivateKey = "";
        private int playbackTokenTtlMinutes = 120;
        /** Lệch quá ngần này giây so với timestamp trong Mux-Signature ⇒ 401 (chống replay). */
        private int webhookToleranceSeconds = 300;
    }

    @Getter
    @Setter
    public static class Share {
        /**
         * F08 A8 — TTL của {@code ShareLinkUnlock}. Legacy dùng JWT HS256 không TTL tường minh trong
         * diagram; 24h là lựa chọn hợp lý cho một phiên xem (khớp {@code UploadSession.sessionTtlHours}
         * ở trên), không phải giá trị lấy từ diagram (diagram không ghi số này ra).
         *
         * <p>Override qua {@code REVIEW_SHARE_UNLOCK_TTL_HOURS} — có mặt trong {@code application.yml}
         * và {@code application-prod.yml} từ 2026-08-26 (F08-10; trước đó default này là đường DUY NHẤT
         * đặt giá trị, tức prod không đổi được nếu không redeploy).
         */
        private int unlockTtlHours = 24;

        /**
         * F08-6 — TTL của {@code GuestSession.expiresAt} (V9). 30 ngày: đủ dài cho một vòng duyệt thật
         * (khách xem, phản hồi, editor sửa, khách duyệt lại) mà vẫn đóng cửa sổ "link /r/ bị chuyển
         * tay 6 tháng sau". Không phải giá trị từ diagram — diagram không có khái niệm hạn cho token
         * guest; con số này đến cùng quyết định của user, xem V9__guest_session_expiry.sql.
         */
        private int guestSessionTtlDays = 30;

        /**
         * F08 D2 — hạn của một mã PIN xác minh email khách. 10 phút, cùng con số
         * {@code AuthServiceImpl.forgotPassword} dùng cho OTP đặt lại mật khẩu: hai thứ giống hệt
         * nhau về bản chất (mã ngắn gửi qua email, nhập lại trong một phiên), nên cùng cửa sổ. Diagram
         * không ghi số này.
         */
        private int pinTtlMinutes = 10;

        /**
         * F08 D2 — số lần nhập sai tối đa trước khi mã chết. 5, cùng {@code verifyOtp} của F01.
         *
         * <p>Bộ đếm này BẮT BUỘC phải sống sót qua exception bị ném — xem
         * {@code GuestSubscriptionServiceImpl.verifyGuestPin}. Đây chính là bẫy F01-12: nếu nhánh sai
         * mã rollback cả transaction thì {@code attempts} không bao giờ tăng và cap này vô nghĩa.
         */
        private int pinMaxAttempts = 5;
    }

    /**
     * F16 D8 — sweep (d) của janitor: re-enqueue webhook đã ghi sổ mà chưa xử lý.
     *
     * <p>Cả hai mốc đều cấu hình được vì chúng là CHÍNH SÁCH VẬN HÀNH, không phải hằng số kỹ thuật —
     * một chính sách lưu trữ viết cứng trong annotation không đổi được nếu không redeploy.
     */
    @Getter
    @Setter
    public static class Webhook {
        /**
         * Chưa xử lý mà mới đến dưới ngần này giờ thì BỎ QUA lượt này: rất có thể listener đang chạy dở.
         * Diagram vẽ cửa sổ 1h..7d và con số này là cận trên của nó.
         */
        private int reenqueueMinAgeHours = 1;
        /**
         * Quá ngần này ngày mà vẫn chưa xử lý ⇒ thôi gửi lại, chuyển sang log {@code WARN} kèm id
         * (thư chết). KHÔNG xoá dòng — đó là bằng chứng duy nhất một webhook đã mất hẳn.
         */
        private int reenqueueMaxAgeDays = 7;
        /** Trần số dòng thư chết được log mỗi lượt — một sự cố dài không được biến log thành hàng nghìn dòng. */
        private int deadLetterLogLimit = 20;
    }

    /**
     * F16 D9 — {@code purgeExpiredTrash}. <b>Không có khoá "bật xoá thật" ở đây, và đó là cố ý.</b>
     *
     * <p>Sweep chạy DRY-RUN vĩnh viễn: {@code ReviewTrashPurgeJanitor} truyền cứng
     * {@code PurgeMode.DRY_RUN}. Bật xoá thật là một quyết định riêng có trigger riêng
     * (OPEN_ITEMS <b>H16</b>) và phải là một thay đổi CODE có người review — không phải một biến môi
     * trường ai đó lật trong lúc đang làm việc khác. Cùng kỷ luật shadow-mode mà F13 D8
     * ({@code MonthlyRank.rank}) và H5 ({@code Task.profileId}) đã dùng.
     */
    @Getter
    @Setter
    public static class Purge {
        /**
         * Cửa sổ thùng rác: version soft-delete lâu hơn ngần này ngày mới thành ứng viên purge.
         * 30 ngày là con số class diagram vẽ ({@code PurgeLib.purgeExpiredTrash(batchSize) : 30 ngày}),
         * và trùng cửa sổ khôi phục 30 ngày của {@code Workspace.hardDeleteAfter} (F02).
         */
        private int trashRetentionDays = 30;
        /** {@code purgeExpiredTrash(batchSize)} — trần một lượt. Một lượt không được nạp cả bảng vào RAM. */
        private int batchSize = 200;
    }
}
