package xyz.hustlytasker.user.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.user.dto.request.SaveDashboardLayoutRequest;
import xyz.hustlytasker.user.dto.response.DashboardLayoutResponse;
import xyz.hustlytasker.user.repository.UserDashboardLayoutRepository;
import xyz.hustlytasker.user.service.DashboardLayoutService;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Xem javadoc {@link DashboardLayoutService}.
 */
@Service
@RequiredArgsConstructor
public class DashboardLayoutServiceImpl implements DashboardLayoutService {

    /** Cỡ mặc định — không lưu, cùng quy ước localStorage cũ của frontend. */
    private static final String DEFAULT_SIZE_PRESET = "comfortable";

    private final UserDashboardLayoutRepository layoutRepository;
    private final ObjectMapper objectMapper;

    @Override
    @Transactional(readOnly = true)
    public DashboardLayoutResponse getMyLayout(String callerUserId) {
        return layoutRepository.findById(callerUserId)
                .map(DashboardLayoutResponse::fromEntity)
                .orElseGet(DashboardLayoutResponse::notSaved);
    }

    @Override
    @Transactional
    public DashboardLayoutResponse saveMyLayout(String callerUserId, SaveDashboardLayoutRequest request) {
        // Id trùng làm widget hiện hai lần trên panel — gộp, giữ lần xuất hiện đầu (đúng vị trí người dùng vừa thả).
        List<String> widgets = List.copyOf(new LinkedHashSet<>(request.getWidgets()));

        Map<String, String> sizePresets = new LinkedHashMap<>();
        if (request.getSizePresets() != null) {
            request.getSizePresets().forEach((widgetId, preset) -> {
                if (!DEFAULT_SIZE_PRESET.equals(preset)) {
                    sizePresets.put(widgetId, preset);
                }
            });
        }

        layoutRepository.upsert(callerUserId,
                objectMapper.writeValueAsString(widgets),
                objectMapper.writeValueAsString(sizePresets),
                LocalDateTime.now());

        return layoutRepository.findById(callerUserId)
                .map(DashboardLayoutResponse::fromEntity)
                .orElseThrow();
    }
}
