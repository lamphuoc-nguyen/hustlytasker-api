package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.billing.service.AgencyBrandService;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.clientchannel.api.ClientRecipientDirectory;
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
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
    /**
     * W7 fix — an address that opted out of the agency's client emails (the contact unsubscribe link, V74) gets none from
     * {@code /r/} either: no PIN, no update, no confirmation — also once it is no longer a live contact of the task.
     */
    private final ClientRecipientDirectory clientRecipientDirectory;

    // ================================================================================ D1

    @Override
    @Transactional
    public void subscribeGuestOnDecision(ShareLink share, String assetId, GuestSession guest) {
        String email = normalizeEmail(guest.getEmail());
        if (email == null) {
            return;
        }
        try {
            if (clientRecipientDirectory.emailOptedOut(share.getWorkspaceId(), email)) {
                // W7: the address said "no more emails from this team" — no pending row, so no PIN either.
                AUDIT_LOG.info("event=REVIEW_GUEST_SUBSCRIPTION_SKIPPED_OPTED_OUT shareLinkId={} assetId={} guestSessionId={}",
                        share.getId(), assetId, guest.getId());
                return;
            }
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
        if (clientRecipientDirectory.emailOptedOut(share.getWorkspaceId(), normalized)) {
            // W7: an opted-out address gets no email from this team, a code included. Answered like a sent code: the
            // response must not tell a stranger which addresses opted out.
            AUDIT_LOG.info("event=REVIEW_GUEST_PIN_SKIPPED_OPTED_OUT shareLinkId={}", share.getId());
            return;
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
                // Client copy: English only (owner rule 2026-10-04, spec §12).
                .message(affected > 0
                        ? "Your email is verified. We'll email you when there's a new version."
                        : "This email was already verified.")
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
        LocalDateTime now = LocalDateTime.now(clock);

        int affected = 0;
        if (subscription.getUnsubscribedAt() == null) {
            subscription.setUnsubscribedAt(now);
            subscriptionRepository.saveAndFlush(subscription);
            affected = 1;
        }
        // W5 review fix: a client message speaks for the whole TASK — subscribersOf merges a person's subscriptions on all
        // its cuts into one recipient carrying the first row's token — so its Unsubscribe link must stop them all, or the
        // next message simply arrives under the next cut's token. Also run when this row was already closed: an old link
        // clicked again still means "stop". A cut of no task stays per (email, cut), as D3 always was.
        ReviewAsset asset = assetRepository.findById(subscription.getAssetId()).orElse(null);
        if (asset != null && asset.getTaskId() != null) {
            affected += subscriptionRepository.unsubscribeEveryCutOfTask(subscription.getEmail(), asset.getTaskId(),
                    asset.getWorkspaceId(), now);
        }

        if (affected == 0) {
            // "single-use-ish" của D3: bấm lại link cũ trong hộp thư là chuyện bình thường, không phải
            // lỗi. Trả về đúng trạng thái đang có và không ghi gì thêm.
            return GuestSubscriptionResponse.builder()
                    .status("UNSUBSCRIBED")
                    .affected(0)
                    .message("You had already unsubscribed from updates for this item.")
                    .build();
        }

        AUDIT_LOG.info("event=REVIEW_GUEST_UNSUBSCRIBED subscriptionId={} assetId={} affected={}",
                subscription.getId(), subscription.getAssetId(), affected);

        return GuestSubscriptionResponse.builder()
                .status("UNSUBSCRIBED")
                .affected(affected)
                .message("You have unsubscribed from updates for this item.")
                .build();
    }

    private GuestSubscription requireSubscription(String token) {
        if (token == null || token.isBlank()) {
            throw new AppException(ErrorCode.GUEST_UNSUBSCRIBE_TOKEN_INVALID);
        }
        return subscriptionRepository.findByUnsubscribeToken(token)
                .orElseThrow(() -> new AppException(ErrorCode.GUEST_UNSUBSCRIBE_TOKEN_INVALID));
    }

    // ================================================================================ D4 (W5-D)

    @Override
    @Transactional(readOnly = true)
    public List<ClientRecipient> subscribersOf(Collection<String> assetIds, String reviewLink) {
        if (assetIds == null || assetIds.isEmpty()) {
            return List.of();
        }
        // §11 "one message per person per event": the first subscription (in the cuts' order) gives the unsubscribe link,
        // exactly as the old multi-cut email did — unsubscribing stays per (email, cut), A11/D3 unchanged.
        Map<String, GuestSubscription> firstByEmail = new LinkedHashMap<>();
        Map<String, Boolean> optedOut = new HashMap<>();
        for (String assetId : new LinkedHashSet<>(assetIds)) {
            if (assetId == null) {
                continue;
            }
            String workspaceId = workspaceOf(assetId);
            for (GuestSubscription subscription : subscriptionRepository.findActiveRecipients(assetId)) {
                String email = normalizeEmail(subscription.getEmail());
                if (email != null && !firstByEmail.containsKey(email) && !optedOut.computeIfAbsent(email,
                        e -> clientRecipientDirectory.emailOptedOut(workspaceId, e))) {
                    firstByEmail.put(email, subscription);
                }
            }
        }
        List<ClientRecipient> out = new ArrayList<>(firstByEmail.size());
        firstByEmail.forEach((email, subscription) -> out.add(ClientRecipient.emailOnly(null, email, reviewLink,
                unsubscribeUrl(subscription))));
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ClientRecipient> decisionConfirmationRecipient(String email, Collection<String> assetIds,
                                                                   String reviewLink) {
        String normalized = normalizeEmail(email);
        if (normalized == null || assetIds == null || assetIds.isEmpty()) {
            return Optional.empty();
        }
        String workspaceId = assetIds.stream().filter(java.util.Objects::nonNull).findFirst().map(this::workspaceOf)
                .orElse(null);
        if (clientRecipientDirectory.emailOptedOut(workspaceId, normalized)) {
            return Optional.empty(); // opted out of the agency's client emails (W7): not even the confirmation
        }
        GuestSubscription first = null;
        for (String assetId : new LinkedHashSet<>(assetIds)) {
            if (assetId == null) {
                continue;
            }
            Optional<GuestSubscription> row = subscriptionRepository.findByEmailAndAssetId(normalized, assetId);
            if (row.isEmpty()) {
                continue;
            }
            if (row.get().getUnsubscribedAt() != null) {
                return Optional.empty(); // said no on this task: no mail of any kind (invariant 3)
            }
            if (first == null) {
                first = row.get();
            }
        }
        return first == null ? Optional.empty()
                : Optional.of(ClientRecipient.emailOnly(null, normalized, reviewLink, unsubscribeUrl(first)));
    }

    /**
     * The portal's confirmation page, NOT the API endpoint (user decision 2026-08-26): GET only previews, POST
     * unsubscribes, so the link in the email must land where the button is.
     */
    private String unsubscribeUrl(GuestSubscription subscription) {
        return reviewProperties.getClientPortalBaseUrl() + "/r/unsubscribe?token=" + subscription.getUnsubscribeToken();
    }

    // ================================================================================ Chung

    /**
     * {@code ShareLink.name} là NULLABLE (V1 baseline) và phần lớn link do
     * {@code getOrCreatePrimaryShareForAsset} sinh ra đều không đặt tên. Không có hàm này thì lá thư
     * PIN đọc thành "trên link <b></b>" — phát hiện bởi test của D2, không phải bởi compiler.
     */
    private static String shareDisplayName(ShareLink share) {
        String name = share.getName();
        // The task's client link carries the internal name CLIENT_BOARD — never shown to a client.
        return (name == null || name.isBlank() || SharesServiceImpl.PRIMARY_SHARE_NAME.equals(name))
                ? "the review link" : name;
    }

    /** The workspace of a cut — the agency whose email opt-outs apply ({@code null} for an unknown cut). */
    private String workspaceOf(String assetId) {
        return assetRepository.findById(assetId).map(ReviewAsset::getWorkspaceId).orElse(null);
    }

    private String assetName(String assetId) {
        return assetRepository.findById(assetId)
                .map(ReviewAsset::getName)
                .orElse("the shared item");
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
