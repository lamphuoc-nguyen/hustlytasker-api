package xyz.hustlytasker.user.dto.response;

import lombok.Builder;
import xyz.hustlytasker.user.entity.UserDashboardLayout;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * {@code GET/PUT /api/v1/users/me/dashboard-layout}.
 *
 * <p>{@code widgets = null} nghĩa là user CHƯA TỪNG lưu bố cục — frontend dùng mặc định của nó (và có thể đẩy bố cục
 * cũ từ localStorage lên). {@code widgets = []} là đã chủ động tắt hết. Xem javadoc {@link UserDashboardLayout}.
 */
@Builder
public record DashboardLayoutResponse(
        List<String> widgets,
        Map<String, String> sizePresets,
        LocalDateTime updatedAt
) {
    public static DashboardLayoutResponse fromEntity(UserDashboardLayout layout) {
        return DashboardLayoutResponse.builder()
                .widgets(layout.getWidgets())
                .sizePresets(layout.getSizePresets() == null ? Map.of() : layout.getSizePresets())
                .updatedAt(layout.getUpdatedAt())
                .build();
    }

    /** Chưa có dòng nào — không phải 404. */
    public static DashboardLayoutResponse notSaved() {
        return DashboardLayoutResponse.builder()
                .widgets(null)
                .sizePresets(Map.of())
                .updatedAt(null)
                .build();
    }
}
