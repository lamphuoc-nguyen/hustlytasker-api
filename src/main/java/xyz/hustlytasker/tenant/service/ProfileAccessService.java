package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.entity.ProfileRole;

public interface ProfileAccessService {

    /**
     * Ném lỗi generic (PROFILE_ACCESS_DENIED) nếu user không có ProfileAccess trong Profile,
     * hoặc role hiện có thấp hơn minRole yêu cầu — không phân biệt 2 trường hợp này qua response
     * để tránh lộ thông tin tồn tại của Profile (chặn dò UUID).
     *
     * <p><b>P6 C8 (2026-09-04) — thêm một cổng thứ hai: Profile phải đang {@code ACTIVE}.</b> Quyền
     * đúng nhưng profile nằm trong thùng rác ⇒ {@code PROFILE_SOFT_DELETED} (1227). Đặt gate ở ĐÂY
     * chứ không rải ra từng service là có chủ đích: đây là 12 call site trên 5 module, và lớp lỗi
     * "một rule enforced trên một path, để hở path kia" đã ngốn 6/12 finding của vòng rà soát
     * F02+F03 (PROJECT_STATE §2.5). Bốn call site KHÔNG đi qua đây ({@code selectProfile},
     * {@code getProfileWorkspaces}, {@code WorkspaceServiceImpl.getLanding},
     * {@code CrossTeamAccessServiceImpl.requestCrossTeamAccess}) tự kiểm tại chỗ vì chúng dùng
     * {@code existsByUserIdAndProfileId} với mã lỗi riêng, không dùng method này.
     *
     * <p>Không có hành vi người dùng nào đổi ở lượt thêm gate này: trước Giai đoạn C của P6, KHÔNG
     * đường code nào ghi được {@code ProfileStatus.SOFT_DELETED} ({@code P6-5} — hằng chết), nên
     * nhánh mới này chưa từng đạt tới được.
     */
    void verifyAccess(String userId, String profileId, ProfileRole minRole);

    /**
     * AF A3 (N44 (4), D-AF-4): như {@link #verifyAccess} (quyền + profile ACTIVE) nhưng KHÔNG hỏi khoá LOCKED theo gói. Dành cho
     * module billing — trang gói/thanh toán là đường duy nhất để mở khoá — và cho allowlist Q-AF-7 = (b).
     */
    void verifyAccessIgnoringLock(String userId, String profileId, ProfileRole minRole);

    /**
     * Như {@link #verifyAccess} nhưng <b>bỏ qua</b> cổng status — chỉ kiểm ProfileAccess + role.
     *
     * <p>Đúng ba caller, cả ba là các thao tác của chính thùng rác Profile (P6 Giai đoạn C):
     * {@code deleteProfile} (phải idempotent: xoá lại một profile đã trong thùng rác là no-op, không
     * phải lỗi), {@code restoreProfile} (nghĩa đen là thao tác trên một profile SOFT_DELETED), và
     * {@code getMyTrashedProfiles} (không có {@code profileId} để kiểm).
     *
     * <p>⚠️ Đây là cửa duy nhất đi vòng qua gate của {@link #verifyAccess}. Thêm caller thứ tư nghĩa là
     * mở một profile trong thùng rác cho một thao tác nghiệp vụ thật — đọc lại §1.1 trước khi làm.
     */
    void verifyAccessAllowingTrashed(String userId, String profileId, ProfileRole minRole);
}
