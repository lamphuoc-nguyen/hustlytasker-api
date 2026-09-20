package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.tenant.entity.PortalAppearance;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.ProfileStatus;

import java.time.LocalDateTime;

/**
 * P8 Giai đoạn D — thân trả về của {@code GET /api/v1/profiles/{profileId}/settings}.
 *
 * <p>Danh sách trường lấy theo hệ cũ ({@code profile-actions.ts:321-341}), kể cả {@code callerRole}:
 * người gọi có thể là bất kỳ vai nào, nhưng chỉ {@code OWNER} mới {@code PATCH} được, nên giao diện
 * cần biết vai của chính mình để quyết định có hiện nút Lưu hay không. Thiếu trường này thì client
 * phải đoán, hoặc phải gọi thêm một endpoint khác.
 *
 * <h2>⚠️ Chỉ trả về {@code portalAccent}, KHÔNG trả nguyên map {@code settings}</h2>
 * Kiểm kê Neon 2026-09-05 (mục D4) cho thấy cột {@code settings} đang chứa <b>hai khoá mà repo Java
 * chưa từng biết tới</b>: {@code theme} và {@code language}. Chúng không thuộc P8, không diagram nào
 * vẽ, và không code Java nào đọc.
 *
 * <p>Trả nguyên map ra API sẽ ngầm biến chúng thành một phần hợp đồng công khai — client sẽ đọc, rồi
 * sẽ gửi lại, rồi sẽ có người coi đó là tính năng. Nguyên tắc áp dụng ở đây: <b>đọc thứ ta sở hữu,
 * giữ nguyên thứ ta không sở hữu.</b> {@code portalAccent} là khoá DUY NHẤT diagram đặt vào
 * {@code settings}, nên nó là khoá duy nhất lộ ra; {@code theme}/{@code language} vẫn được bảo toàn
 * nguyên vẹn ở đường ghi (merge theo khoá, xem {@code UpdateProfileSettingsRequest}).
 */
@Data
@Builder
public class ProfileSettingsResponse {

    private String id;
    private String name;
    private String bannerUrl;
    private String logoUrl;

    /**
     * Khoá {@code portalAccent} trong jsonb {@code settings}, hoặc {@code null} nếu chưa đặt.
     * ⚠️ Kiểm kê Neon 2026-09-05: <b>chưa hàng nào</b> trong production có khoá này.
     */
    private String portalAccent;

    /** Velox portal appearance (VX-D20), defaults filled in — see {@link PortalAppearance}. */
    private PortalAppearance.Theme portalTheme;
    private boolean portalShowProjectHeader;
    private boolean portalHeaderCollapsed;
    private boolean portalShowAgencyBranding;

    private ProfileStatus status;
    private LocalDateTime deletedAt;
    private LocalDateTime hardDeleteAfter;
    private LocalDateTime createdAt;

    /** Vai của CHÍNH người gọi trên profile này — xem javadoc lớp. */
    private ProfileRole callerRole;

    public static ProfileSettingsResponse fromEntity(Profile profile, ProfileRole callerRole) {
        PortalAppearance appearance = PortalAppearance.read(profile.getSettings());
        return ProfileSettingsResponse.builder()
                .id(profile.getId())
                .name(profile.getName())
                .bannerUrl(profile.getBannerUrl())
                .logoUrl(profile.getLogoUrl())
                .portalAccent(appearance.accent())
                .portalTheme(appearance.theme())
                .portalShowProjectHeader(appearance.showProjectHeader())
                .portalHeaderCollapsed(appearance.headerCollapsed())
                .portalShowAgencyBranding(appearance.showAgencyBranding())
                .status(profile.getStatus())
                .deletedAt(profile.getDeletedAt())
                .hardDeleteAfter(profile.getHardDeleteAfter())
                .createdAt(profile.getCreatedAt())
                .callerRole(callerRole)
                .build();
    }
}
