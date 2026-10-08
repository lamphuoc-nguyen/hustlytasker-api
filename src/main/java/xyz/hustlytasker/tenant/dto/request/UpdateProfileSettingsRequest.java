package xyz.hustlytasker.tenant.dto.request;

import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * P8 Giai đoạn D — thân của {@code PATCH /api/v1/profiles/{profileId}/settings}.
 *
 * <h2>Vì sao lớp này viết setter bằng tay thay vì {@code @Setter} của Lombok</h2>
 * Đây là điểm KHÁC BIỆT cốt lõi với {@code UpdateMyProfileRequest} của Giai đoạn B, và nó không phải
 * chuyện phong cách. Hệ cũ kiểm <b>{@code !== undefined} từng trường</b>
 * ({@code profile-actions.ts:361-368}): gửi thiếu một trường ⇒ <b>không đụng tới nó</b>; gửi
 * {@code null} tường minh ⇒ <b>xoá nó</b>. Hai thứ đó là hai ý định khác nhau.
 *
 * <p>Một POJO Java thường <b>không phân biệt được</b> hai trường hợp đó — cả hai đều cho ra field
 * {@code null}. Nếu coi {@code null} là "xoá", thì một client chỉ muốn đổi {@code name} sẽ vô tình
 * xoá sạch {@code bannerUrl} và {@code logoUrl}. Nếu coi {@code null} là "bỏ qua", thì <b>không có
 * cách nào xoá</b> banner/logo nữa — một hành vi hệ cũ đang có.
 *
 * <p>Giải pháp ở đây: Jackson chỉ gọi setter khi khoá <b>có mặt</b> trong JSON (kể cả khi giá trị là
 * {@code null}). Nên một cờ {@code *Provided} bật trong setter cho ra đúng ngữ nghĩa
 * {@code !== undefined}, không cần thư viện mới ({@code JsonNullable}) và không cần
 * {@code Optional<String>} — thứ mà Jackson map nhập nhằng tuỳ cấu hình.
 *
 * <p>⚠️ <b>Đừng thêm {@code @Setter} của Lombok vào lớp này.</b> Nó sẽ sinh setter đè lên setter viết
 * tay, cờ {@code *Provided} vĩnh viễn {@code false}, và mọi lượt PATCH lặng lẽ thành no-op. Không
 * test nào của Jackson bắt được — chỉ test tích hợp qua HTTP mới thấy.
 *
 * <h2>Đối lập có chủ đích với Giai đoạn B</h2>
 * {@code PATCH /api/v1/users/me} là <b>GHI ĐÈ</b> (hệ cũ ghi {@code data.x || null} vô điều kiện);
 * endpoint này là <b>MERGE</b>. Hai endpoint nằm cạnh nhau trong CÙNG một file hệ cũ mà ngữ nghĩa
 * PATCH ngược nhau — đã ghi cảnh báo này ở cả hai đầu để không ai suy cái này ra cái kia.
 */
@Getter
@NoArgsConstructor
public class UpdateProfileSettingsRequest {

    private String name;
    private String bannerUrl;
    private String logoUrl;
    private String portalAccent;
    /** Velox portal appearance (VX-D20) — see {@code PortalAppearance}. "LIGHT"/"DARK"; null or anything else resets. */
    private String portalTheme;
    private Boolean portalShowProjectHeader;
    private Boolean portalHeaderCollapsed;
    private Boolean portalShowAgencyBranding;

    private boolean nameProvided;
    private boolean bannerUrlProvided;
    private boolean logoUrlProvided;
    private boolean portalAccentProvided;
    private boolean portalThemeProvided;
    private boolean portalShowProjectHeaderProvided;
    private boolean portalHeaderCollapsedProvided;
    private boolean portalShowAgencyBrandingProvided;

    public void setName(String name) {
        this.name = name;
        this.nameProvided = true;
    }

    public void setBannerUrl(String bannerUrl) {
        this.bannerUrl = bannerUrl;
        this.bannerUrlProvided = true;
    }

    public void setLogoUrl(String logoUrl) {
        this.logoUrl = logoUrl;
        this.logoUrlProvided = true;
    }

    public void setPortalAccent(String portalAccent) {
        this.portalAccent = portalAccent;
        this.portalAccentProvided = true;
    }

    public void setPortalTheme(String portalTheme) {
        this.portalTheme = portalTheme;
        this.portalThemeProvided = true;
    }

    public void setPortalShowProjectHeader(Boolean portalShowProjectHeader) {
        this.portalShowProjectHeader = portalShowProjectHeader;
        this.portalShowProjectHeaderProvided = true;
    }

    public void setPortalHeaderCollapsed(Boolean portalHeaderCollapsed) {
        this.portalHeaderCollapsed = portalHeaderCollapsed;
        this.portalHeaderCollapsedProvided = true;
    }

    public void setPortalShowAgencyBranding(Boolean portalShowAgencyBranding) {
        this.portalShowAgencyBranding = portalShowAgencyBranding;
        this.portalShowAgencyBrandingProvided = true;
    }

    /** Không trường nào có mặt trong JSON ⇒ hệ cũ trả *"Không có thay đổi nào."* thay vì im lặng OK. */
    public boolean isEmptyPatch() {
        return !nameProvided && !bannerUrlProvided && !logoUrlProvided && !portalAccentProvided
                && !portalThemeProvided && !portalShowProjectHeaderProvided && !portalHeaderCollapsedProvided
                && !portalShowAgencyBrandingProvided;
    }
}
