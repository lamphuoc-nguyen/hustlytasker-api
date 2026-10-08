package xyz.hustlytasker.analytics.service.impl;

import xyz.hustlytasker.billing.service.EntitlementsService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

/**
 * P4 — {@code callerIsClient}, cổng dùng chung của <b>bốn</b> đường đọc scope theo profile:
 * {@code getLivePresence} (B), {@code getSessionTrends} / {@code getRecentEventLogs} /
 * {@code getFrictionData} (F).
 *
 * <h2>Vì sao rút ra một bean thay vì chép sang service thứ hai</h2>
 * Hệ cũ có <b>đúng một</b> hàm {@code callerIsClient} ({@code tracking-actions.ts:145-160}) và cả
 * bốn hành động gọi chung nó. Giai đoạn B port nó thành một method {@code private} vì lúc đó chỉ có
 * một người dùng; Giai đoạn F là người dùng thứ hai. Chép sang là tạo hai nguồn sự thật cho một lá
 * chắn bảo mật — đúng thứ {@code D2} cấm với dữ liệu và có giá còn cao hơn với guard: vá một bản mà
 * quên bản kia thì không test nào ở phía bên kia đỏ.
 *
 * <h2>⚠️ HAI vế, không phải một — và vế thứ hai là lý do bản vá gốc tồn tại</h2>
 * Hệ cũ kiểm cả {@code User.role === 'CLIENT'} <b>và</b> {@code ProfileAccess.role === 'CLIENT'}:
 * một tài khoản có thể là {@code USER} ở cấp toàn cục nhưng chỉ là {@code CLIENT} <i>trong profile
 * này</i>. Bỏ vế thứ hai là để lọt đúng nhóm người mà {@code AUDIT HT-034} sinh ra để chặn — khách
 * hàng nhìn thấy dữ liệu nội bộ của nhân sự (danh sách ai đang online, role, nhật ký thao tác, xu
 * hướng truy cập).
 *
 * <h2>Fail closed ở cả hai chỗ không chắc chắn</h2>
 * {@code userId} rỗng ⇒ {@code true} (coi như khách). Không tìm thấy {@code User} ⇒ {@code true}.
 * Không tìm thấy {@code ProfileAccess} ⇒ {@code true} — <b>khác hệ cũ</b> ({@code pa?.role ===
 * 'CLIENT'} cho {@code false} khi {@code pa} là {@code undefined}), đổi ở OC A2 (OPEN_ITEMS N47-1, 2026-09-17).
 * Lý lẽ cũ "trục {@code activeProfileId} trong JWT đã quyết định" chỉ đúng tại lúc phát token: claim sống 15 phút,
 * nên người vừa bị gỡ khỏi profile vẫn đọc được hiện diện/nhật ký của nhân sự tới khi token hết hạn.
 */
@Component
@RequiredArgsConstructor
public class AnalyticsCallerGuard {

    private final UserRepository userRepository;
    private final ProfileAccessRepository profileAccessRepository;
    private final EntitlementsService entitlementsService;

    /** @return {@code true} nếu người gọi là khách hàng ⇒ caller phải trả về danh sách RỖNG. */
    public boolean callerIsClient(String userId, String profileId) {
        if (userId == null) {
            return true;
        }
        // F17 E: KPI/phân tích là tính năng Agency+ (BG7 nửa đầu) — cổng dùng chung của cả bốn cụm analytics.
        entitlementsService.requireFeature(profileId, "ANALYTICS");
        boolean globalClient = userRepository.findById(userId)
                .map(u -> u.getRole() == UserRole.CLIENT)
                .orElse(true);
        if (globalClient) {
            return true;
        }
        // OC A2 (OPEN_ITEMS N47-1): thiếu ProfileAccess ⇒ true (fail closed). Claim activeProfileId chỉ được phát khi còn
        // ProfileAccess (ProfileServiceImpl.selectProfile), nhưng access token sống 15 phút — người vừa bị thu hồi vẫn cầm nó.
        return profileAccessRepository.findByUserIdAndProfileId(userId, profileId)
                .map(pa -> pa.getRole() == ProfileRole.CLIENT)
                .orElse(true);
    }
}
