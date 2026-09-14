package xyz.hustlytasker.auth.dto.request;

import xyz.hustlytasker.user.entity.UserRole;

/**
 * AF E2 (D-AF-17) — {@code role} tuỳ chọn, chỉ {@code USER} | {@code CLIENT}. Bỏ trống ⇒ trả về {@code roleBeforeLock}.
 * Kiểm tập giá trị ở service (sau guard), không bằng Bean Validation: người không phải admin phải nhận 403, không phải 400.
 */
public record UnlockUserRequest(UserRole role) {
}
