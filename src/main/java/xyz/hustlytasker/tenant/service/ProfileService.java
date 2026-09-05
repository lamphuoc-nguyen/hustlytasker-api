package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.dto.request.CreateProfileRequest;
import xyz.hustlytasker.tenant.dto.request.CreateWorkspaceRequest;
import xyz.hustlytasker.tenant.dto.response.ProfileMemberResponse;
import xyz.hustlytasker.tenant.dto.response.ProfileResponse;
import xyz.hustlytasker.tenant.dto.response.ProfileTrashResponse;
import xyz.hustlytasker.tenant.dto.response.SelectProfileResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceResponse;

import java.util.List;

public interface ProfileService {

    ProfileResponse createProfile(String userId, CreateProfileRequest request);

    List<ProfileResponse> getMyProfiles(String userId);

    List<WorkspaceResponse> getProfileWorkspaces(String userId, String profileId);

    SelectProfileResponse selectProfile(String userId, String role, Integer sessionVersion, String profileId);

    WorkspaceResponse createWorkspace(String userId, String profileId, CreateWorkspaceRequest request);

    /**
     * Thùng rác Workspace của một Profile.
     *
     * <p><b>P6 `H9` (2026-09-05) — đổi trục quyền, chủ dự án chốt {@code Q7}.</b> Trước: chỉ
     * {@code ProfileRole.OWNER} thấy (F02 D5). Nay: caller thấy đúng những workspace <b>mình là
     * {@code WorkspaceRole.OWNER}</b> — tức đúng những cái mình khôi phục được.
     *
     * <p>Điều này đóng {@code P6-22}: {@code deleteWorkspace}/{@code restoreWorkspace} vốn đã đòi
     * workspace OWNER, nên trước đây người xoá được thì không nhìn thấy, còn profile OWNER thì nhìn thấy
     * mà không khôi phục được.
     *
     * <p>⚠️ <b>Schema KHÔNG có cột "người tạo workspace"</b> (kiểm 2026-09-05: không ở
     * {@code Workspace.java}, không ở {@code V1__baseline.sql}), nên "người tạo" được ánh xạ sang
     * <b>{@code WorkspaceMember} role {@code OWNER}</b> — thứ {@code createWorkspace} tự cấp cho người
     * tạo. Hai khái niệm chỉ lệch nhau khi quyền sở hữu được chuyển đi sau đó; lúc ấy người đang OWNER
     * là người thấy thùng rác, không phải người tạo ban đầu.
     */
    List<WorkspaceResponse> getWorkspaceTrash(String userId, String profileId);

    /**
     * P6 C2 — soft-delete một Profile: {@code status=SOFT_DELETED}, {@code deletedAt=now(clock)},
     * {@code hardDeleteAfter=now+30d}. Chỉ OWNER (nguyên văn state diagram P6:
     * <i>"deleteProfileAction - chỉ OWNER"</i>).
     *
     * <p><b>Idempotent</b> — xoá lại một Profile đã trong thùng rác là no-op và KHÔNG reset cửa sổ 30
     * ngày, cùng hợp đồng {@code WorkspaceServiceImpl.deleteWorkspace} và
     * {@code ClientServiceImpl.deleteClient}.
     *
     * <p><b>C11 (2026-09-05) — cascade trạng thái xuống Workspace.</b> Mọi Workspace {@code ACTIVE} của
     * Profile này chuyển sang {@code SUSPENDED}, tức thôi hiển thị ở mọi listing. Chủ dự án chốt điều này
     * ở {@code Q4} sau khi {@code P6-13} chỉ ra rằng nếu không cascade thì mọi route
     * {@code /api/v1/workspaces/**} vẫn chạy bình thường trên một Profile mà UI nói đã xoá.
     *
     * <p>⚠️ <b>{@code SUSPENDED}, KHÔNG phải {@code SOFT_DELETED}</b> — khác biệt này là an toàn dữ liệu,
     * không phải khẩu vị đặt tên. {@code hardDeleteExpiredWorkspaces} (cron {@code 0 0 3 * * *},
     * <b>đang chạy thật</b>) quét đúng {@code status = SOFT_DELETED}, nên hạ workspace xuống giá trị đó sẽ
     * lặng lẽ hẹn giờ <b>xoá vĩnh viễn</b> toàn bộ dữ liệu của một Profile mới chỉ bị xoá MỀM — trong khi
     * chính Profile ấy không có cron xoá cứng nào ({@code Q-P6-1} = (a)). Và nó cho không thứ mà
     * {@code P6-13} từng nói là schema thiếu: một cách phân biệt <i>"workspace bị ẩn theo Profile"</i> với
     * <i>"workspace người dùng tự bỏ vào thùng rác"</i>, nên {@link #restoreProfile} biết chính xác phải
     * kéo lại cái nào mà không cần thêm cột.
     *
     * <p><b>Vẫn KHÔNG cascade xuống Task/Client/Review.</b> Chúng nằm dưới Workspace và Workspace đã
     * {@code SUSPENDED} thì mọi cổng {@code loadActiveWorkspace}/{@code requireActiveWorkspace} đã chặn —
     * không cần (và không nên) đi sâu hơn. Schema cũng không cascade ({@code P6-2}: mọi FK trỏ về
     * {@code Profile} là {@code SET NULL} hoặc {@code RESTRICT}).
     */
    void deleteProfile(String userId, String profileId);

    /**
     * P6 C5 — khôi phục một Profile trong thùng rác. OWNER, và chỉ trong cửa sổ 30 ngày (đọc bằng bean
     * {@code Clock}, không {@code LocalDateTime.now()} trần — xem D5 của checklist).
     *
     * <p><b>C11</b> — nghịch đảo chính xác của lượt xoá: chỉ Workspace {@code SUSPENDED} được kéo lên
     * {@code ACTIVE}. Workspace đang {@code SOFT_DELETED} (người dùng tự tay bỏ vào thùng rác, có cửa sổ
     * 30 ngày của riêng nó) <b>ở lại thùng rác</b> — khôi phục Profile không phải là "hoàn tác mọi thứ
     * từng xảy ra trong Profile này".
     *
     * <p>Không có "khôi phục một phần" như {@code restoreClient} (P6 B2c): Profile không có cây con
     * cùng loại và không có guard trùng tên nào ở cấp này, nên không có gì để bỏ lại.
     */
    ProfileResponse restoreProfile(String userId, String profileId);

    /**
     * P6 C6 — thùng rác Profile của chính caller. Chỉ trả Profile mà caller là {@code OWNER}, đối xứng
     * với {@link #getWorkspaceTrash} (F02 D5).
     */
    List<ProfileTrashResponse> getMyTrashedProfiles(String userId);

    // B4: roster của Profile (dựa trên ProfileAccess — nguồn sự thật cho "ai có quyền vào Profile này",
    // không phải aggregate WorkspaceMember, xem giải thích trong F03_MEMBERSHIP_INVITE_CHECKLIST.md A4/B4).
    List<ProfileMemberResponse> getProfileMembers(String userId, String profileId);
}
