package xyz.hustlytasker.analytics.repository;

import java.time.LocalDateTime;

/**
 * P4 {@code F5} — hai cột duy nhất mà bản đồ nhiệt "điểm ma sát" cần
 * ({@code getFrictionData}: {@code select: { createdAt: true, eventType: true }}).
 *
 * <p>Đọc đúng hai cột chứ không {@code SELECT e} là có chủ đích: ma trận 7×24 chỉ cộng trọng số theo
 * thứ và giờ, nên kéo cả {@code metadata} (jsonb tự do, có thể lớn) của bảy ngày sự kiện về chỉ để
 * vứt đi là chi phí không đổi lấy gì — và là cách nhanh nhất biến một endpoint thống kê thành một
 * endpoint ngốn bộ nhớ.
 */
public interface EventTypeAtProjection {

    LocalDateTime getCreatedAt();

    String getEventType();
}
