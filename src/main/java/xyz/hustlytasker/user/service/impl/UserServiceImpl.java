package xyz.hustlytasker.user.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.media.service.ImageVariant;
import xyz.hustlytasker.media.service.MediaService;
import xyz.hustlytasker.user.audit.UserAuditPort;
import xyz.hustlytasker.user.dto.request.UpdateMyProfileRequest;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;
import xyz.hustlytasker.user.service.UserService;

import java.time.LocalDateTime;

@Slf4j
@Service
@RequiredArgsConstructor // Tự động inject UserRepository thông qua constructor
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;
    private final UserAuditPort userAuditPort;
    private final MediaService mediaService;

    @Override
    public User getUserByUsername(String username) {
        log.info("Fetching user by username: {}", username);

        // Tìm trong DB, nếu không thấy thì ném lỗi chuẩn của hệ thống common đã định nghĩa
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
    }

    /**
     * {@inheritDoc}
     *
     * <h2>Không có gate "phiên còn sống" ở đây, và đó là đúng</h2>
     * Hệ cũ mở đầu bằng {@code isSessionLive(session)} ({@code profile-actions.ts:199-200}, "AUDIT
     * HT-033 fix") vì {@code getSession()} của nó chỉ giải mã JWT, không chạm DB — nên nó không
     * thấy được tài khoản đã bị khoá hay phiên đã bị thu hồi. <b>Repo này không có lỗ đó.</b>
     * {@code JwtAuthenticationFilter} load {@code User} thật từ DB mỗi request rồi kiểm CẢ HAI
     * điều kiện trước khi dựng {@code Authentication}: {@code isAccountNonLocked()} và
     * {@code sessionVersion} của token khớp {@code sessionVersion} trong DB. Một tài khoản bị khoá
     * hoặc một phiên đã thu hồi không bao giờ tới được method này.
     *
     * <p>Thêm một gate thứ hai ở đây sẽ là lớp bảo vệ không bao giờ đỏ trong test — đúng hình dạng
     * {@code P7-15} mà mục C8 của checklist P8 vừa từ chối cho nhánh impersonation. Ghi ra đây để
     * người sau đọc {@code profile-actions.ts} không tưởng là port sót.
     *
     * <h2>Chuỗi rỗng quy về {@code null}</h2>
     * Hệ cũ ghi {@code data.nickname || null} ({@code profile-actions.ts:206-207}): trong
     * JavaScript, chuỗi rỗng là falsy nên form gửi ô trống lên sẽ XOÁ giá trị, chứ không lưu
     * {@code ""}. {@link #blankToNull} giữ đúng ngữ nghĩa đó. Bỏ bước này thì cột sẽ dần chứa lẫn
     * lộn {@code null} và {@code ""} — hai thứ mà mọi câu {@code IS NULL} phía sau đọc khác nhau.
     *
     * <h2>Ghi đè vô điều kiện, không phải merge</h2>
     * Hệ cũ ghi cả hai cột mỗi lượt, không kiểm {@code undefined}. Giữ nguyên: gửi thiếu một
     * trường tức là xoá nó. Đây là điểm KHÁC {@code updateProfileSettings} của Giai đoạn D, nơi
     * hệ cũ kiểm {@code !== undefined} từng trường ({@code profile-actions.ts:361-368}) — hai
     * endpoint cạnh nhau trong cùng một file hệ cũ mà ngữ nghĩa PATCH khác nhau, nên đừng suy cái
     * này ra cái kia.
     */
    @Override
    @Transactional
    public User updateMyProfile(String callerUserId, UpdateMyProfileRequest request) {
        // Load lại từ DB thay vì dùng bản `User` mà filter đã gắn vào SecurityContext: bản đó
        // detached (load ngoài transaction), nên set field trên nó sẽ không được flush.
        User user = userRepository.findById(callerUserId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        user.setNickname(blankToNull(request.getNickname()));
        user.setPhoneNumber(blankToNull(request.getPhoneNumber()));
        User saved = userRepository.save(user);

        recordProfileUpdateAudit(callerUserId);
        return saved;
    }

    @Override
    @Transactional
    public User updateAvatar(String callerUserId, org.springframework.web.multipart.MultipartFile file) {
        User user = userRepository.findById(callerUserId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        // ⚠️ Xử lý ảnh + đẩy lên R2 xảy ra TRƯỚC khi ghi DB, và nó gọi ra ngoài mạng bên trong một
        // @Transactional. Chấp nhận có ý thức: đảo lại (ghi DB trước, upload sau) sẽ để lại một
        // avatarUrl trỏ vào object không tồn tại nếu upload hỏng — hỏng nhìn thấy được, còn chiều
        // này chỉ giữ transaction lâu hơn. Nếu p99 xấu thì đây là chỗ nhìn đầu tiên (F1e).
        String url = mediaService.storeImage(ImageVariant.AVATAR, callerUserId, file);
        user.setAvatarUrl(url);
        User saved = userRepository.save(user);

        recordAudit(callerUserId, "user.avatar_updated");
        return saved;
    }

    @Override
    @Transactional
    public User updatePaymentQr(String callerUserId, org.springframework.web.multipart.MultipartFile file,
                                String bankName, String accountNum) {
        User user = userRepository.findById(callerUserId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        String url = mediaService.storeImage(ImageVariant.PAYMENT_QR, callerUserId, file);
        // `P8-9` — ba cột một lượt. Hệ cũ ghi thẳng giá trị nhận được, kể cả rỗng
        // (`upload-actions.ts:104-107`), nên KHÔNG thêm @NotBlank: bắt buộc hai ô đó sẽ chặn một
        // lượt cập nhật mà hôm nay người dùng làm được.
        user.setPaymentQrUrl(url);
        user.setPaymentBankName(blankToNull(bankName));
        user.setPaymentAccountNum(blankToNull(accountNum));
        User saved = userRepository.save(user);

        recordAudit(callerUserId, "user.payment_qr_updated");
        return saved;
    }

    /**
     * B4 — dòng {@code AuditLog} cho {@code user.profile_updated}.
     *
     * <p><b>BỌC try/catch — luật P7 F1 vế (a).</b> Hàng {@code User} còn nguyên sau thao tác và
     * hai cột vừa ghi tự kể lại giá trị mới, nên mất một dòng audit không làm mất vết. Vế (b) thì
     * thoả (caller {@code @Transactional}) — nhưng luật đòi CẢ HAI mới được để trần.
     *
     * <p>⚠️ <b>Cả hai trục tenant đều {@code null}</b>: một người sửa nickname của chính mình
     * không thuộc workspace nào và không thuộc profile nào — họ có thể là thành viên của nhiều
     * profile cùng lúc, và request này không mang {@code workspaceId} (hệ cũ nhận tham số đó chỉ
     * để {@code revalidatePath}, không dùng vào lượt ghi). Bộ lọc theo workspace/profile của P7 vì
     * thế KHÔNG thấy dòng này, và đó là đúng — nó không thuộc tenant nào để mà lọc. Xem javadoc
     * {@link UserAuditPort}.
     */
    private void recordProfileUpdateAudit(String userId) {
        recordAudit(userId, "user.profile_updated");
    }

    /** Dùng chung cho cả ba hành động tự-sửa-hồ-sơ. Bọc — luật P7 F1 vế (a), hàng User còn nguyên. */
    private void recordAudit(String userId, String action) {
        try {
            userAuditPort.record(null, null, userId, action, "User", userId);
        } catch (RuntimeException e) {
            log.warn("user.audit_write_failed action={} userId={}", action, userId, e);
        }
    }

    /** Ngữ nghĩa {@code value || null} của hệ cũ, viết lại cho Java. Xem javadoc trên. */
    private String blankToNull(String value) {
        return (value == null || value.isEmpty()) ? null : value;
    }

    @Override
    public java.util.Optional<User> findById(String id) {
        return userRepository.findById(id);
    }

    @Override
    public java.util.Optional<User> findByEmail(String email) {
        return userRepository.findByEmail(email);
    }

    @Override
    public java.util.Optional<User> findByUsername(String username) {
        return userRepository.findByUsername(username);
    }

    @Override
    public java.util.Optional<User> findByGoogleId(String googleId) {
        return userRepository.findByGoogleId(googleId);
    }

    @Override
    public User save(User user) {
        return userRepository.save(user);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<User> searchForAdmin(String likePattern, UserRole role, Pageable pageable) {
        return role == null
                ? userRepository.searchForAdmin(likePattern, pageable)
                : userRepository.searchForAdminByRole(likePattern, role, pageable);
    }

    @Override
    @Transactional
    public int lockIfLockable(String userId, LocalDateTime now) {
        return userRepository.lockIfLockable(userId, now);
    }

    @Override
    @Transactional
    public int unlockIfLocked(String userId, UserRole role, LocalDateTime now) {
        return userRepository.unlockIfLocked(userId, role.name(), now);
    }
}
