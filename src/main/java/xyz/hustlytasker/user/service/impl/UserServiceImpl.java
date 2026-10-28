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
import xyz.hustlytasker.common.audit.AuditPort;
import xyz.hustlytasker.user.dto.request.UpdateMyProfileRequest;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.lookup.UserLookupGuardPort;
import xyz.hustlytasker.user.repository.UserRepository;
import xyz.hustlytasker.user.service.UserService;

import java.time.LocalDateTime;

@Slf4j
@Service
@RequiredArgsConstructor // Tự động inject UserRepository thông qua constructor
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;
    private final AuditPort userAuditPort;
    private final MediaService mediaService;
    private final UserLookupGuardPort userLookupGuardPort;

    @Override
    public User getUserByUsername(String callerUserId, String username) {
        // OC B2: trần TRƯỚC lượt đọc DB — người quét không mua được câu SELECT miễn phí nào.
        if (!userLookupGuardPort.isLookupAllowed(callerUserId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        // Không chung profile ⇒ CÙNG mã với "không tồn tại": tách mã là trả lời hộ kẻ dò rằng username này có thật.
        if (!user.getId().equals(callerUserId) && !userLookupGuardPort.sharesAnActiveProfile(callerUserId, user.getId())) {
            throw new AppException(ErrorCode.USER_NOT_FOUND);
        }
        return user;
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
    public User updateMyProfile(String callerUserId, String impersonatorId, UpdateMyProfileRequest request) {
        rejectDuringImpersonation(callerUserId, impersonatorId, "updateMyProfile");
        // Load lại từ DB thay vì dùng bản `User` mà filter đã gắn vào SecurityContext: bản đó
        // detached (load ngoài transaction), nên set field trên nó sẽ không được flush.
        User user = userRepository.findById(callerUserId)
                .orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));

        // V103: a body that names neither profile field (the web's automatic time-zone sync) leaves them as they are.
        if (request.touchesProfile()) {
            user.setNickname(blankToNull(request.getNickname()));
            user.setPhoneNumber(blankToNull(request.getPhoneNumber()));
        }
        // V103 (deadline time zones): merged — null keeps, "" clears, an IANA id sets it (else 400).
        if (request.getTimeZone() != null) {
            user.setTimeZone(validTimeZone(request.getTimeZone()));
        }
        User saved = userRepository.save(user);

        recordProfileUpdateAudit(callerUserId);
        return saved;
    }

    /** An IANA zone id as the JDK knows it ("Europe/London"), null for blank; anything else is 400. */
    private static String validTimeZone(String timeZone) {
        String trimmed = timeZone.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        try {
            // Region ids only: "+07:00" or "GMT+7" are offsets, not zones — they do not follow daylight saving.
            java.time.ZoneId zone = java.time.ZoneId.of(trimmed);
            if (!(zone instanceof java.time.ZoneOffset) && java.time.ZoneId.getAvailableZoneIds().contains(zone.getId())) {
                return zone.getId();
            }
        } catch (java.time.DateTimeException e) {
            // falls through to the 400
        }
        throw new AppException(ErrorCode.BAD_REQUEST, "timeZone is not a known IANA time zone (e.g. Europe/London)");
    }

    @Override
    @Transactional
    public User updateAvatar(String callerUserId, String impersonatorId, org.springframework.web.multipart.MultipartFile file) {
        rejectDuringImpersonation(callerUserId, impersonatorId, "updateAvatar");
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
    public User updatePaymentQr(String callerUserId, String impersonatorId, org.springframework.web.multipart.MultipartFile file,
                                String bankName, String accountNum) {
        rejectDuringImpersonation(callerUserId, impersonatorId, "updatePaymentQr");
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

    /**
     * OC B1 (OPEN_ITEMS N47-5, Q-OC-1): cùng khuôn H22 của {@code AuthServiceImpl.changePassword} — đứng TRƯỚC mọi thứ
     * (không tốn một lượt đọc DB, không xử lý ảnh, không đẩy R2). {@code impersonatorId} đến từ claim JWT qua controller,
     * không đọc {@code SecurityContextHolder} ở service để guard unit-test được. Log dòng WARN chứ không ghi AuditLog: thao
     * tác không xảy ra, không có gì để đối chiếu ngoài việc admin đã thử.
     */
    private static void rejectDuringImpersonation(String callerUserId, String impersonatorId, String action) {
        if (impersonatorId != null) {
            log.warn("event=IMPERSONATE_ACTION_BLOCKED action={} impersonatorId={} targetUserId={}",
                    action, impersonatorId, callerUserId);
            throw new AppException(ErrorCode.IMPERSONATE_ACTION_BLOCKED);
        }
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

    /** {@inheritDoc} */
    @Override
    @Transactional
    public User createUser(User user) {
        user.setEmail(User.normalizeEmail(user.getEmail()));
        if (user.getEmail() != null && userRepository.findByEmail(user.getEmail()).isPresent()) {
            throw new AppException(ErrorCode.USER_ALREADY_EXISTS);
        }
        try {
            return userRepository.saveAndFlush(user);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            if (violatesAccountUniqueness(e)) {
                log.info("user.create_refused_duplicate reason=unique_index");
                throw new AppException(ErrorCode.USER_ALREADY_EXISTS);
            }
            throw e;
        }
    }

    /** The unique indexes that make two accounts "the same": e-mail (V78), username and Google id (V1 baseline). */
    private static final java.util.Set<String> ACCOUNT_UNIQUE_INDEXES =
            java.util.Set.of("user_email_lower_key", "user_username_key", "user_googleid_key");

    private static boolean violatesAccountUniqueness(org.springframework.dao.DataIntegrityViolationException e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof org.hibernate.exception.ConstraintViolationException cve && cve.getConstraintName() != null
                    && ACCOUNT_UNIQUE_INDEXES.contains(cve.getConstraintName().replace("\"", "").toLowerCase(java.util.Locale.ROOT))) {
                return true;
            }
            String message = t.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(java.util.Locale.ROOT);
                if (ACCOUNT_UNIQUE_INDEXES.stream().anyMatch(lower::contains)) {
                    return true;
                }
            }
        }
        return false;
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
