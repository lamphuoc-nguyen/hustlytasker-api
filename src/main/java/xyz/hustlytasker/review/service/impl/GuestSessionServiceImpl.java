package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.entity.GuestSession;
import xyz.hustlytasker.review.repository.GuestSessionRepository;
import xyz.hustlytasker.review.service.GuestSessionService;
import xyz.hustlytasker.review.util.GuestTokenGenerator;

import java.time.Clock;
import java.time.LocalDateTime;

/** F08 B4/B5. Đối chiếu sequence cụm 2 (#23-27) và cụm 3 msg#37-39. */
@Service
@RequiredArgsConstructor
public class GuestSessionServiceImpl implements GuestSessionService {

    private final GuestSessionRepository guestSessionRepository;
    private final ReviewProperties reviewProperties;
    private final Clock clock;

    @Override
    @Transactional
    public IdentityResult createGuestSession(String shareLinkId, String name, String email, String userAgent) {
        String rawToken = GuestTokenGenerator.generate();
        LocalDateTime now = LocalDateTime.now(clock);
        // KHÔNG set .id() thủ công — xem giải thích ở GuestShareGateServiceImpl.unlock(), cùng bug
        // (StaleObjectStateException) bắt được bằng cách gọi endpoint thật.
        //
        // saveAndFlush, KHÔNG phải save (sửa 2026-08-26, Giai đoạn C — xem F08-15). Hàng này là BẢN
        // GHI TÁC GIẢ mà hai bảng khác trỏ FK tới: ReviewComment.guestSessionId và
        // TaskStatusHistory.changedByGuestSessionId. Để nó nằm trong hàng đợi persist chưa flush thì
        // Hibernate được tự do sắp thứ tự INSERT theo loại entity, và dòng TaskStatusHistory của C6
        // có thể ra trước dòng GuestSession này — Postgres kiểm FK ngay tại câu lệnh, nên kết quả là
        // một ConstraintViolationException 400 cho khách, ở một endpoint không hề sai logic. Không
        // test nào của Giai đoạn B thấy được (B chưa có bảng nào trỏ FK vào GuestSession); nó lộ ra
        // đúng ở request đầu tiên của C mà đường đồng bộ Task chạy tới. Flush ngay là cách duy nhất
        // để "danh tính có trước, mọi thứ trỏ tới nó có sau" thành sự thật ở tầng SQL chứ không chỉ
        // ở tầng lời gọi Java.
        GuestSession session = guestSessionRepository.saveAndFlush(GuestSession.builder()
                .shareLinkId(shareLinkId)
                .tokenHash(GuestTokenGenerator.hash(rawToken))
                .name(name)
                .email(email)
                .userAgent(userAgent)
                .firstSeenAt(now)
                .lastSeenAt(now)
                // F08-6 (V9): token có hạn. KHÔNG dedup theo (shareLinkId, email) — user đã chốt giữ
                // nguyên hành vi cũ, mỗi lần nhập danh tính là một session mới. Hai vế của F08-6 được
                // trả lời khác nhau, đừng gộp chúng lại khi đọc.
                .expiresAt(now.plusDays(reviewProperties.getShare().getGuestSessionTtlDays()))
                .build());
        return new IdentityResult(rawToken, session);
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<GuestSession> findGuestByToken(String shareLinkId, String bearerToken) {
        if (bearerToken == null || bearerToken.isBlank()) {
            return java.util.Optional.empty();
        }
        // Cùng hai bộ lọc của resolveGuestForWrite (namespaced theo share, còn hạn) — chỉ khác là không đóng dấu
        // lastSeenAt: đây là đường đọc, không mở transaction ghi cho một lượt poll danh sách.
        return guestSessionRepository
                .findByShareLinkIdAndTokenHash(shareLinkId, GuestTokenGenerator.hash(bearerToken))
                .filter(s -> s.getExpiresAt().isAfter(LocalDateTime.now(clock)));
    }

    @Override
    @Transactional
    public GuestSession resolveGuestForWrite(String shareLinkId, String bearerToken, String inlineName, String inlineEmail, String userAgent) {
        if (bearerToken != null && !bearerToken.isBlank()) {
            // F08 A7 — namespaced, không bao giờ tra tokenHash một mình (xem GuestSessionRepository).
            // F08-6 (V9) — hết hạn xử lý y hệt "không tìm thấy": rơi xuống nhánh inline nếu request có
            // đủ name+email, ngược lại GUEST_IDENTITY_REQUIRED. Đúng khuôn isUnlocked lọc
            // ShareLinkUnlock.expiresAt. KHÔNG xoá hàng hết hạn ở đây (cũng không có janitor nào làm
            // việc đó): GuestSession là bản ghi tác giả của comment/quyết định — xem V9.
            GuestSession session = guestSessionRepository
                    .findByShareLinkIdAndTokenHash(shareLinkId, GuestTokenGenerator.hash(bearerToken))
                    .filter(s -> s.getExpiresAt().isAfter(LocalDateTime.now(clock)))
                    .orElse(null);
            if (session != null) {
                session.setLastSeenAt(LocalDateTime.now(clock));
                return guestSessionRepository.save(session);
            }
            // Token sai/hết hạn khỏi share này — KHÔNG âm thầm rơi xuống nhánh inline nếu caller
            // không kèm inline info, để tránh một token hỏng bị coi như "chưa từng đăng nhập" rồi
            // lặng lẽ tạo session thứ hai. Rơi xuống dưới vẫn đúng nếu inline info CÓ mặt.
        }
        if (inlineName != null && !inlineName.isBlank() && inlineEmail != null && !inlineEmail.isBlank()) {
            return createGuestSession(shareLinkId, inlineName, inlineEmail, userAgent).guestSession();
        }
        // msg#22/#39: không có session hợp lệ VÀ không có đủ thông tin để tạo mới — xem javadoc
        // interface, đây là "OR", không phải yêu cầu session bắt buộc phải có sẵn.
        throw new AppException(ErrorCode.GUEST_IDENTITY_REQUIRED);
    }
}
