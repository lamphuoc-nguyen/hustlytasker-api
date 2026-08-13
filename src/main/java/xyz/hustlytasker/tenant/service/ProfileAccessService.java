package xyz.hustlytasker.tenant.service;

import xyz.hustlytasker.tenant.entity.ProfileRole;

public interface ProfileAccessService {

    /**
     * Ném lỗi generic (PROFILE_ACCESS_DENIED) nếu user không có ProfileAccess trong Profile,
     * hoặc role hiện có thấp hơn minRole yêu cầu — không phân biệt 2 trường hợp này qua response
     * để tránh lộ thông tin tồn tại của Profile (chặn dò UUID).
     */
    void verifyAccess(String userId, String profileId, ProfileRole minRole);
}
