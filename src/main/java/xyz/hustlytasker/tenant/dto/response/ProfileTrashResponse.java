package xyz.hustlytasker.tenant.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileStatus;

import java.time.LocalDateTime;

/**
 * P6 Giai đoạn C, mục C6 — {@code GET /api/v1/profiles/trash}.
 *
 * <p><b>DTO riêng chứ không thêm hai cột vào {@link ProfileResponse}</b>, cùng khuôn
 * {@code ClientTrashResponse} của F15 Giai đoạn G: {@code deletedAt}/{@code hardDeleteAfter} chỉ có
 * nghĩa cho màn Thùng rác, và {@code ProfileResponse} là thứ {@code GET /profiles/me} trả về cho mọi
 * client trên mọi màn hình — hai trường luôn {@code null} ở đó là nhiễu, không phải thông tin.
 *
 * <p>{@link #hardDeleteAfter} là <b>hạn khôi phục</b>, không phải hạn xoá cứng. Sau {@code Q-P6-1} = (a)
 * (2026-09-04) KHÔNG có cron hard-delete profile nào tồn tại: quá hạn thì profile chỉ mất quyền khôi
 * phục và nằm lại vĩnh viễn. Tên cột giữ nguyên vì nó là cột có sẵn từ {@code V1__baseline.sql} và
 * đối xứng với {@code Workspace}/{@code Client}; ý nghĩa thật thì viết ở đây và ở §6 của checklist.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProfileTrashResponse {

    private String id;
    private String name;
    private String logoUrl;
    private ProfileStatus status;
    private LocalDateTime deletedAt;
    private LocalDateTime hardDeleteAfter;

    public static ProfileTrashResponse fromEntity(Profile profile) {
        return ProfileTrashResponse.builder()
                .id(profile.getId())
                .name(profile.getName())
                .logoUrl(profile.getLogoUrl())
                .status(profile.getStatus())
                .deletedAt(profile.getDeletedAt())
                .hardDeleteAfter(profile.getHardDeleteAfter())
                .build();
    }
}
