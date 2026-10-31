package xyz.hustlytasker.tenant.util;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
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
     * OC D2 (N55): key {@code pg_advisory_xact_lock} tuần tự hoá mọi lượt hạ/gỡ OWNER của MỘT profile. {@code hashtext} là một
     * namespace 32-bit dùng chung cho mọi advisory lock của dự án — tiền tố là bắt buộc (cùng cảnh báo ở
     * {@code PayrollLockRepository}/{@code InvoiceRepository}/{@code ProjectRepository}). Public để test JDBC cầm đúng khoá này.
     */
    public static String ownersLockKey(String profileId) {
        return "tenant:profile-owners:" + profileId;
    }

    /** Key of {@code ProfileAccessRepository#acquireMemberLock}: one person in one agency (same namespace rule as above). */
    public static String memberLockKey(String profileId, String userId) {
        return "tenant:profile-member:" + profileId + ":" + userId;
    }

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
     *
     * <p>OC D2 (N55): đếm DƯỚI {@code pg_advisory_xact_lock} theo profile. Trước đó đếm rồi xoá là hai lệnh rời: hai OWNER gỡ nhau cùng
     * lúc đều đếm thấy 2, đều qua, hai lệnh xoá rơi vào hai hàng khác nhau nên không chờ nhau ⇒ profile 0 OWNER. Khoá sống tới hết
     * transaction của caller, nên lượt thứ hai chỉ đếm sau khi lượt đầu commit. Bắt buộc có transaction đang mở — ngoài transaction
     * khoá được thả ngay và guard thành vô nghĩa im lặng, nên ném lỗi thay vì đếm bừa.
     */
    public void ensureNotLastOwner(ProfileAccess access) {
        if (access.getRole() != ProfileRole.OWNER) {
            return;
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("ProfileMemberGuard.ensureNotLastOwner phải chạy trong transaction (advisory lock theo transaction)");
        }
        profileAccessRepository.acquireOwnersLock(ownersLockKey(access.getProfileId()));
        long ownerCount = profileAccessRepository.countByProfileIdAndRole(access.getProfileId(), ProfileRole.OWNER);
        if (ownerCount <= 1) {
            throw new AppException(ErrorCode.PROFILE_LAST_OWNER);
        }
    }
}
