package xyz.hustlytasker.tenant.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;

/**
 * F03-2: đối xứng cấp Profile của {@link WorkspaceMemberGuard}. Trước khi sửa, cấp Workspace có
 * guard OWNER-cuối được chăm kỹ (D1/D2/D4) còn cấp Profile — cấp cao hơn, hệ quả nặng hơn — không
 * có guard nào: một Profile ADMIN xoá được sạch quyền của Profile OWNER qua E4, và Profile có thể
 * còn 0 OWNER. Không endpoint nào trong F02/F03 đổi được {@code ProfileRole}, nên trạng thái đó
 * chỉ sửa được bằng tay trong DB.
 */
@Component
@RequiredArgsConstructor
public class ProfileMemberGuard {

    private final ProfileAccessRepository profileAccessRepository;

    /**
     * Chặn caller thao tác lên thành viên có quyền CAO HƠN HẲN mình (điển hình: ADMIN đụng OWNER).
     *
     * <p>Cố ý dùng "cao hơn hẳn" chứ không phải "cao hơn hoặc bằng": nếu chặn cả trường hợp bằng
     * nhau thì OWNER cũng không thao tác được lên OWNER khác, và {@link #ensureNotLastOwner} sẽ
     * thành code chết vì không còn đường nào chạm tới một OWNER được nữa.
     */
    public void ensureCanActOn(ProfileAccess caller, ProfileAccess target) {
        if (target.getRole().outranks(caller.getRole())) {
            throw new AppException(ErrorCode.PROFILE_TARGET_OUTRANKS_CALLER);
        }
    }

    /**
     * Chặn thao tác khi {@code access} là OWNER duy nhất còn lại của Profile. No-op với mọi role
     * khác OWNER — giống hệt hợp đồng của {@link WorkspaceMemberGuard#ensureNotLastOwner}.
     */
    public void ensureNotLastOwner(ProfileAccess access) {
        if (access.getRole() != ProfileRole.OWNER) {
            return;
        }
        long ownerCount = profileAccessRepository.countByProfileIdAndRole(access.getProfileId(), ProfileRole.OWNER);
        if (ownerCount <= 1) {
            throw new AppException(ErrorCode.PROFILE_LAST_OWNER);
        }
    }
}
