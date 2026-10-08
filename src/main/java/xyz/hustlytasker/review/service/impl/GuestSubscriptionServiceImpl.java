package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.auth.service.MailBrand;
import xyz.hustlytasker.billing.service.AgencyBrandService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.dto.response.GuestSubscriptionResponse;
import xyz.hustlytasker.review.dto.response.UnsubscribePreviewResponse;
import xyz.hustlytasker.review.entity.GuestEmailVerification;
import xyz.hustlytasker.review.entity.GuestSession;
import xyz.hustlytasker.review.entity.GuestSubscription;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.repository.GuestEmailVerificationRepository;
import xyz.hustlytasker.review.repository.GuestSubscriptionRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.service.GuestSessionService;
import xyz.hustlytasker.review.service.GuestShareGateService;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.dto.response.GuestNotificationStatusResponse;
import xyz.hustlytasker.review.service.GuestSubscriptionService;
import xyz.hustlytasker.review.util.GuestTokenGenerator;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * F08 D1-D5. Xem javadoc của {@link GuestSubscriptionService} cho ba bất biến của cụm.
 *
 * <p><b>Thứ tự lệnh ghi không được xáo</b>, cùng lý do đã ghi ở {@code GuestDecisionServiceImpl}:
 * {@code markVerified} là {@code @Modifying(clearAutomatically = true)} và xoá sạch persistence
 * context, nên mọi thứ cần bền vững phải {@code saveAndFlush} TRƯỚC nó.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GuestSubscriptionServiceImpl implements GuestSubscriptionService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final GuestSubscriptionRepository subscriptionRepository;
    private final GuestEmailVerificationRepository verificationRepository;
    private final ReviewAssetRepository assetRepository;
    private final GuestShareGateService guestShareGateService;
    private final GuestSessionService guestSessionService;
    private final ShareLinkItemRepository shareLinkItemRepository;
    private final EmailService emailService;
    private final ReviewProperties reviewProperties;
    private final Clock clock;
    private final AgencyBrandService agencyBrandService;

    // ================================================================================ D1

    @Override
    @Transactional
    public void subscribeGuestOnDecision(ShareLink share, String assetId, GuestSession guest) {
        String email = normalizeEmail(guest.getEmail());
        if (email == null) {
            return;
        }
        try {
            // ON CONFLICT DO NOTHING làm cả ba việc cùng lúc — xem javadoc repository. Giá trị trả về
            // là thứ quyết định có phát PIN hay không, và đó là điểm mấu chốt: 0 nghĩa là đã có dòng
            // (pending / đã verify / đã huỷ) nên KHÔNG có email nào được gửi. Không có nhánh này thì
            // mỗi lần khách bấm lại nút duyệt là một lá thư "xác minh email" nữa rơi vào hộp thư của
            // người đã huỷ đăng ký.
            int inserted = subscriptionRepository.insertPendingIfAbsent(
                    UUID.randomUUID().toString(),
                    email,
                    assetId,
                    share.getId(),
                    guest.getId(),
                    GuestTokenGenerator.generate(),
                    LocalDateTime.now(clock));

            if (inserted == 1) {
                issuePin(share, email, null);
                AUDIT_LOG.info("event=REVIEW_GUEST_SUBSCRIPTION_PENDING shareLinkId={} assetId={} guestSessionId={}",
                        share.getId(), assetId, guest.getId());
            }
        } catch (Exception e) {
            // msg#49 là tác dụng phụ của quyết định, không phải điều kiện của nó — xem javadoc
            // interface. Ném ở đây sẽ biến một cú duyệt video đã ghi xong thành 500 cho khách.
            log.error("F08 D1: không tạo được đăng ký chờ cho assetId={} shareLinkId={}", assetId, share.getId(), e);
        }
    }

    // ================================================================================ D2

    @Override
    @Transactional
    public void requestGuestPin(String slug, String unlockToken, String email, String requestIp) {
        // requireShare, không phải resolveGate: xin mã là một THAO TÁC. Link chết/hết hạn/chưa mở khoá
        // phải là lỗi thật ở đây, đúng khuôn createIdentity của B4.
        ShareLink share = guestShareGateService.requireShare(slug, unlockToken);
        String normalized = normalizeEmail(email);
        if (normalized == null) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        issuePin(share, normalized, requestIp);
    }

    /**
     * Phát một mã mới và giết mọi mã cũ còn sống của {@code (email, shareLinkId)}.
     *
     * <p>Bước giết mã cũ KHÔNG phải dọn dẹp cho gọn: nếu bỏ nó, xin mã 5 lần là có 5 mã cùng hiệu lực
     * và trần "5 lần thử" thực tế thành 25 — xem {@code consumeAllActive}.
     */
    private void issuePin(ShareLink share, String normalizedEmail, String requestIp) {
        LocalDateTime now = LocalDateTime.now(clock);
        verificationRepository.consumeAllActive(normalizedEmail, share.getId(), now);

        String pin = generate6DigitPin();
        verificationRepository.saveAndFlush(GuestEmailVerification.builder()
                .email(normalizedEmail)
                // sha256 giống PasswordResetOTP của F01: 6 chữ số thì băm không chống nổi vét cạn
                // ngoại tuyến nếu DB rò rỉ — thứ thật sự bảo vệ là cap `attempts` + hạn 10 phút, và
                // băm ở đây là để một lần đọc log/dump không lộ thẳng mã đang sống.
                .codeHash(GuestTokenGenerator.hash(pin))
                .shareLinkId(share.getId())
                .attempts(0)
                .expiresAt(now.plusMinutes(reviewProperties.getShare().getPinTtlMinutes()))
                .requestIp(requestIp)
                .createdAt(now)
                .build());

        emailService.sendGuestSubscriptionPin(normalizedEmail, pin, shareDisplayName(share),
                agencyBrandService.forWorkspace(share.getWorkspaceId()).toMailBrand());
    }

    @Override
    // F01-12 nguyên văn, và D2 nêu đích danh: nhánh sai mã phải GHI được attempts+1 rồi mới ném.
    // Thiếu noRollbackFor thì exception cuốn theo cả lượt +1, `attempts` vĩnh viễn bằng 0, và cap 5
    // lần trở thành một con số chỉ tồn tại trong javadoc. Test bắt buộc đi qua HTTP thật — gọi thẳng
    // method trong unit test là bỏ qua proxy @Transactional, tức bỏ qua đúng thứ đang được kiểm.
    @Transactional(noRollbackFor = AppException.class)
    public GuestSubscriptionResponse verifyGuestPin(String slug, String unlockToken, String email, String code, String requestIp) {
        ShareLink share = guestShareGateService.requireShare(slug, unlockToken);
        String normalized = normalizeEmail(email);
        if (normalized == null) {
            throw new AppException(ErrorCode.GUEST_PIN_INVALID);
        }

        LocalDateTime now = LocalDateTime.now(clock);
        GuestEmailVerification verification = verificationRepository
                .findLatestActiveForUpdate(normalized, share.getId(), now)
                // Không có mã nào đang sống — gộp chung GUEST_PIN_INVALID với "mã sai" một cách có
                // chủ đích: tách ra là trả lời hộ kẻ dò rằng email này có đang chờ xác minh hay không.
                .orElseThrow(() -> new AppException(ErrorCode.GUEST_PIN_INVALID));

        int maxAttempts = reviewProperties.getShare().getPinMaxAttempts();

        if (!verification.getCodeHash().equals(GuestTokenGenerator.hash(code.trim()))) {
            int attempts = verification.getAttempts() + 1;
            verification.setAttempts(attempts);
            boolean burned = attempts >= maxAttempts;
            if (burned) {
                // Không có cột invalidatedAt ở bảng di sản này — consumedAt kiêm luôn vai trò đó.
                verification.setConsumedAt(now);
            }
            verificationRepository.saveAndFlush(verification);
            AUDIT_LOG.info("event=REVIEW_GUEST_PIN_FAILED shareLinkId={} attempts={} burned={}",
                    share.getId(), attempts, burned);
            throw new AppException(burned ? ErrorCode.GUEST_PIN_TOO_MANY_ATTEMPTS : ErrorCode.GUEST_PIN_INVALID);
        }

        verification.setConsumedAt(now);
        // saveAndFlush TRƯỚC markVerified: markVerified xoá sạch persistence context
        // (clearAutomatically = true), nên một save() chưa flush ở đây sẽ bị vứt đi trong im lặng —
        // đúng con bug đã tốn hai test của F06 để tìm ra.
        verificationRepository.saveAndFlush(verification);

        int affected = subscriptionRepository.markVerified(normalized, share.getId(), requestIp, now);

        AUDIT_LOG.info("event=REVIEW_GUEST_PIN_VERIFIED shareLinkId={} subscriptionsVerified={}",
                share.getId(), affected);

        return GuestSubscriptionResponse.builder()
                // affected == 0 vẫn là 200: mã đúng, chỉ là không còn đăng ký chờ nào (khách xác minh
                // rồi bấm lại, hoặc đã tự huỷ trong lúc đó). Trạng thái cuối đúng ý khách — biến nó
                // thành lỗi chỉ tạo ra một màn hình đỏ vô nghĩa.
                .status(affected > 0 ? "VERIFIED" : "NONE")
                .affected(affected)
                .message(affected > 0
                        ? "Đã xác minh email. Bạn sẽ nhận thông báo khi có bản mới."
                        : "Email đã được xác minh trước đó.")
                .build();
    }

    // ================================================================================ D3

    @Override
    @Transactional(readOnly = true)
    public UnsubscribePreviewResponse previewUnsubscribe(String token) {
        GuestSubscription subscription = requireSubscription(token);
        return UnsubscribePreviewResponse.builder()
                .maskedEmail(maskEmail(subscription.getEmail()))
                .assetName(assetName(subscription.getAssetId()))
                .alreadyUnsubscribed(subscription.getUnsubscribedAt() != null)
                .build();
    }

    @Override
    @Transactional
    public GuestSubscriptionResponse unsubscribeGuestByToken(String token) {
        GuestSubscription subscription = requireSubscription(token);

        if (subscription.getUnsubscribedAt() != null) {
            // "single-use-ish" của D3: bấm lại link cũ trong hộp thư là chuyện bình thường, không phải
            // lỗi. Trả về đúng trạng thái đang có và không ghi gì thêm.
            return GuestSubscriptionResponse.builder()
                    .status("UNSUBSCRIBED")
                    .affected(0)
                    .message("Bạn đã huỷ nhận thông báo cho nội dung này từ trước.")
                    .build();
        }

        subscription.setUnsubscribedAt(LocalDateTime.now(clock));
        subscriptionRepository.saveAndFlush(subscription);

        AUDIT_LOG.info("event=REVIEW_GUEST_UNSUBSCRIBED subscriptionId={} assetId={}",
                subscription.getId(), subscription.getAssetId());

        return GuestSubscriptionResponse.builder()
                .status("UNSUBSCRIBED")
                .affected(1)
                .message("Đã huỷ nhận thông báo cho nội dung này.")
                .build();
    }

    private GuestSubscription requireSubscription(String token) {
        if (token == null || token.isBlank()) {
            throw new AppException(ErrorCode.GUEST_UNSUBSCRIBE_TOKEN_INVALID);
        }
        return subscriptionRepository.findByUnsubscribeToken(token)
                .orElseThrow(() -> new AppException(ErrorCode.GUEST_UNSUBSCRIBE_TOKEN_INVALID));
    }

    // ================================================================================ D4

    @Override
    @Transactional(readOnly = true)
    public void notifyGuestsOfAsset(String assetId, String shareSlug) {
        List<GuestSubscription> recipients = subscriptionRepository.findActiveRecipients(assetId);
        if (recipients.isEmpty()) {
            // Trạng thái BÌNH THƯỜNG, không phải cảnh báo: A11 nói rõ chỉ người đã xác minh mới nhận
            // thư, nên một asset chưa ai xác minh thì đúng là không có ai để gửi.
            log.debug("F08 D4: assetId={} chưa có người nhận đã xác minh — không gửi thư", assetId);
            return;
        }

        String assetName = assetName(assetId);
        // OC F1 (BG6): một lần cho cả lượt — mọi người nhận cùng một asset nên cùng một agency.
        MailBrand brand = assetRepository.findById(assetId)
                .map(a -> agencyBrandService.forWorkspace(a.getWorkspaceId()).toMailBrand())
                .orElse(MailBrand.product());
        String reviewUrl = reviewProperties.getClientPortalBaseUrl() + "/r/" + shareSlug;

        for (GuestSubscription recipient : recipients) {
            try {
                emailService.sendGuestAssetReadyEmail(
                        recipient.getEmail(),
                        assetName,
                        reviewUrl,
                        // Trang xác nhận của portal, KHÔNG phải endpoint API — quyết định của user
                        // 2026-08-26: GET chỉ xem trước, POST mới huỷ, nên link trong thư phải trỏ
                        // tới chỗ có nút bấm.
                        reviewProperties.getClientPortalBaseUrl() + "/r/unsubscribe?token=" + recipient.getUnsubscribeToken(),
                        brand);
            } catch (Exception e) {
                // Một người nhận hỏng không được chặn những người còn lại. (Đường bình thường thì
                // EmailService là @Async nên đến đây đã return ngay; try/catch này chỉ có tác dụng
                // khi ai đó gọi impl trực tiếp — test — hoặc khi bản thân việc dispatch async hỏng.)
                log.error("F08 D4: không gửi được thư cho một người nhận của assetId={}", assetId, e);
            }
        }

        AUDIT_LOG.info("event=REVIEW_GUEST_ASSET_NOTIFIED assetId={} recipients={}", assetId, recipients.size());
    }

    // ================================================================================ Chung

    /**
     * {@code ShareLink.name} là NULLABLE (V1 baseline) và phần lớn link do
     * {@code getOrCreatePrimaryShareForAsset} sinh ra đều không đặt tên. Không có hàm này thì lá thư
     * PIN đọc thành "trên link <b></b>" — phát hiện bởi test của D2, không phải bởi compiler.
     */
    private static String shareDisplayName(ShareLink share) {
        String name = share.getName();
        return (name == null || name.isBlank()) ? "link chia sẻ" : name;
    }

    private String assetName(String assetId) {
        return assetRepository.findById(assetId)
                .map(ReviewAsset::getName)
                .orElse("nội dung được chia sẻ");
    }

    /** Cùng chuẩn hoá với {@code AuthServiceImpl}: lowercase + trim, để UNIQUE (email, assetId) không bị qua mặt bằng chữ hoa. */
    private static String normalizeEmail(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        return email.toLowerCase().trim();
    }

    /** {@code someone@example.com} thành {@code s*****e@example.com}. Xem javadoc UnsubscribePreviewResponse. */
    private static String maskEmail(String email) {
        int at = email.indexOf('@');
        if (at <= 1) {
            return "***" + (at >= 0 ? email.substring(at) : "");
        }
        String local = email.substring(0, at);
        return local.charAt(0) + "*****" + local.charAt(local.length() - 1) + email.substring(at);
    }

    private static String generate6DigitPin() {
        return String.valueOf(100000 + SECURE_RANDOM.nextInt(900000));
    }

    // ================================================================================ RV E6

    @Override
    @Transactional(readOnly = true)
    public GuestNotificationStatusResponse getGuestNotificationStatus(String slug, String unlockToken, String guestToken,
                                                                      String assetId) {
        ShareLink share = guestShareGateService.requireShare(slug, unlockToken);
        GuestSession guest = guestSessionService.findGuestByToken(share.getId(), guestToken)
                .orElseThrow(() -> new AppException(ErrorCode.GUEST_IDENTITY_REQUIRED));
        // Asset phải nằm trong board của link — không thì endpoint này là máy dò "email X có theo dõi asset Y không".
        if (!shareLinkItemRepository.existsByShareLinkIdAndAssetId(share.getId(), assetId)) {
            throw new AppException(ErrorCode.GUEST_VERSION_NOT_IN_SHARE);
        }
        boolean subscribed = subscriptionRepository.findByEmailAndAssetId(guest.getEmail(), assetId)
                .filter(sub -> sub.getVerifiedAt() != null && sub.getUnsubscribedAt() == null)
                .isPresent();
        return GuestNotificationStatusResponse.builder()
                .assetId(assetId)
                .email(guest.getEmail())
                .subscribed(subscribed)
                .build();
    }
}
