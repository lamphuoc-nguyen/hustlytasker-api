package xyz.hustlytasker.tenant.entity;

/**
 * ⚠️ THỨ TỰ KHAI BÁO LÀ BUSINESS LOGIC: ordinal nhỏ hơn nghĩa là quyền cao hơn. Chèn thêm 1 role
 * vào giữa sẽ đổi nghĩa mọi so sánh quyền mà compiler không báo gì — dùng {@link #isAtLeast} /
 * {@link #outranks} thay vì so sánh {@code ordinal()} trực tiếp ở call site, và xem
 * {@code WorkspaceRoleOrderTest} (test khoá thứ tự này lại).
 */
public enum WorkspaceRole {
    OWNER,
    ADMIN,
    MEMBER;

    /** {@code true} nếu role này có quyền tối thiểu bằng {@code minRole} (bằng hoặc cao hơn). */
    public boolean isAtLeast(WorkspaceRole minRole) {
        return this.ordinal() <= minRole.ordinal();
    }

    /** {@code true} nếu role này có quyền cao hơn hẳn {@code other} (không tính bằng nhau). */
    public boolean outranks(WorkspaceRole other) {
        return this.ordinal() < other.ordinal();
    }
}
