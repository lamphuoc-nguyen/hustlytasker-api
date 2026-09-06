package xyz.hustlytasker.analytics.repository;

import java.time.LocalDateTime;

/**
 * P4 {@code F5} — một hàng của bảng nhật ký sự kiện ({@code getRecentEventLogs}).
 *
 * <p>Đúng tập cột hệ cũ {@code select}: {@code username}/{@code nickname}/{@code avatarUrl} của
 * người thực hiện, cộng {@code eventType}/{@code featureName}/{@code createdAt} của chính sự kiện.
 * <b>Không</b> {@code metadata} — xem javadoc {@code Event} ({@code H3}).
 */
public interface EventLogProjection {

    String getId();

    LocalDateTime getCreatedAt();

    String getUsername();

    String getNickname();

    String getAvatarUrl();

    String getEventType();

    String getFeatureName();
}
