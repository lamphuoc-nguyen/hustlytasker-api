package xyz.hustlytasker.analytics.repository;

import xyz.hustlytasker.user.entity.UserRole;

import java.time.LocalDateTime;

/**
 * P4 {@code B7} — projection cho {@link UserPresenceRepository#findLiveByProfileId}.
 *
 * <p>Bốn trường của {@code User} lấy đúng bằng danh sách {@code select} của hệ cũ
 * ({@code tracking-actions.ts}, {@code getLivePresence}): {@code username}, {@code nickname},
 * {@code role}, {@code avatarUrl}. Không lấy thêm gì — {@code email}, {@code phoneNumber} và ba cột
 * {@code payment*} <b>không được</b> đi vào bảng hiện diện (mục {@code H3} rà rò dữ liệu).
 */
public interface LivePresenceProjection {

    String getUserId();

    String getUsername();

    String getNickname();

    String getAvatarUrl();

    UserRole getRole();

    String getStatus();

    LocalDateTime getLastHeartbeat();
}
