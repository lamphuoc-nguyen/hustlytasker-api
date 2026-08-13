package xyz.hustlytasker.tenant.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F03-7 / F02-5: thứ tự khai báo của {@link ProfileRole} và {@link WorkspaceRole} LÀ business logic
 * — mọi so sánh quyền trong tenant đều dựa vào nó. Chèn thêm 1 role vào giữa sẽ đổi nghĩa toàn bộ
 * mà compiler không báo gì; trước đây không có test nào bảo vệ thứ tự này. Test này cố ý viết thứ
 * tự ra tường minh: nếu ai đó đổi enum, test đỏ và buộc phải rà lại các guard.
 */
class RoleOrderTest {

    @Test
    void profileRole_declarationOrderIsHighestToLowestAuthority() {
        assertArrayEquals(
                new ProfileRole[]{ProfileRole.OWNER, ProfileRole.ADMIN, ProfileRole.USER, ProfileRole.CLIENT},
                ProfileRole.values());
    }

    @Test
    void workspaceRole_declarationOrderIsHighestToLowestAuthority() {
        assertArrayEquals(
                new WorkspaceRole[]{WorkspaceRole.OWNER, WorkspaceRole.ADMIN, WorkspaceRole.MEMBER},
                WorkspaceRole.values());
    }

    @Test
    void profileRole_isAtLeastTreatsEqualRoleAsSufficient() {
        assertTrue(ProfileRole.OWNER.isAtLeast(ProfileRole.ADMIN));
        assertTrue(ProfileRole.ADMIN.isAtLeast(ProfileRole.ADMIN));
        assertFalse(ProfileRole.USER.isAtLeast(ProfileRole.ADMIN));
        assertFalse(ProfileRole.CLIENT.isAtLeast(ProfileRole.USER));
    }

    @Test
    void profileRole_outranksIsStrict() {
        assertTrue(ProfileRole.OWNER.outranks(ProfileRole.ADMIN));
        assertFalse(ProfileRole.OWNER.outranks(ProfileRole.OWNER));
        assertFalse(ProfileRole.ADMIN.outranks(ProfileRole.OWNER));
    }

    @Test
    void workspaceRole_isAtLeastAndOutranksAgreeWithDeclarationOrder() {
        assertTrue(WorkspaceRole.OWNER.isAtLeast(WorkspaceRole.MEMBER));
        assertTrue(WorkspaceRole.MEMBER.isAtLeast(WorkspaceRole.MEMBER));
        assertFalse(WorkspaceRole.MEMBER.isAtLeast(WorkspaceRole.ADMIN));

        assertTrue(WorkspaceRole.ADMIN.outranks(WorkspaceRole.MEMBER));
        assertFalse(WorkspaceRole.ADMIN.outranks(WorkspaceRole.ADMIN));
        assertFalse(WorkspaceRole.MEMBER.outranks(WorkspaceRole.OWNER));
    }
}
