package xyz.hustlytasker.portal.audit;

import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * P7 F1 (2026-09-03) — xem {@link #record} về {@code REQUIRES_NEW} và đánh đổi của nó.
 */
@Service
@RequiredArgsConstructor
public class AuditLogServiceImpl implements AuditLogService {

    private final AuditLogRepository auditLogRepository;
    // F05 A9: Clock injectable, không LocalDateTime.now() trần (đúng bài học OPEN_ITEMS N11).
    private final Clock clock;
    // P5 MỤC 5 (2026-09-08) — thay nối chuỗi JSON tay (`"{\"impersonatorId\":\"" + impId + "\"}"`)
    // bằng ObjectMapper thật, cùng khuôn AuditDataRedactor/TaskServiceImpl trong chính module này.
    // Nối tay không escape được: một impersonatorId (hay trường nào thêm vào sau) chứa `"` hoặc `\`
    // sinh ra jsonb hỏng, và JdbcTypeCode(SqlTypes.JSON) ném lỗi lúc INSERT — biến một dòng audit
    // best-effort thành một exception giữa transaction REQUIRES_NEW của chính nó.
    private final ObjectMapper objectMapper;

    /**
     * <h2>P7 F1 — vì sao {@code REQUIRES_NEW}, và nó đánh đổi cái gì</h2>
     *
     * <p><b>Vấn đề nó giải quyết ({@code P7-15}).</b> Trước lượt này method không có {@code @Transactional}
     * nào, nên nó chạy trong transaction của CALLER. Với caller có {@code @Transactional} — 11 trong 15
     * điểm ghi — {@code save()} chỉ đưa entity vào persistence context; câu INSERT chạy lúc <b>flush</b>,
     * tức lúc commit, <b>SAU khi khối {@code try/catch} của caller đã đóng</b>. Nghĩa là lớp bảo vệ
     * "audit hỏng không được làm hỏng nghiệp vụ" mà {@code finance} và {@code tenant} đang dùng
     * <b>không thể hoạt động</b> ở 11 chỗ kia, dù có viết y hệt.
     *
     * <p>Sự tương ứng lúc phát hiện là hoàn hảo và đáng nhớ: <b>4 chỗ đã bọc = đúng 4 chỗ nằm NGOÀI
     * transaction; 11 chỗ chưa bọc = đúng 11 chỗ nằm TRONG transaction.</b> Không javadoc nào ở
     * {@code crm}/{@code payroll}/{@code sharelink} nhắc tới transaction — khuôn code này lan theo
     * <i>chỗ lỗi tình cờ phát ra ngay</i>, không theo chỗ cần.
     *
     * <p>{@code REQUIRES_NEW} tạm treo transaction của caller và chạy lượt ghi audit trong một transaction
     * VẬT LÝ riêng. INSERT commit (hoặc hỏng) <b>ngay tại lời gọi này</b>, nên {@code try/catch} của caller
     * bắt được thật.
     *
     * <p><b>ĐÁNH ĐỔI, quyết định của chủ dự án 2026-09-03:</b> dòng audit commit độc lập, nên nếu giao dịch
     * nghiệp vụ <b>rollback vì lý do khác</b> sau lời gọi này, dòng audit <b>vẫn ở lại</b> — nhật ký sẽ có
     * một dòng cho một hành động chưa từng xảy ra. Chủ dự án chọn kiểu sai này thay vì kiểu sai ngược lại
     * (<i>thiếu dòng cho việc đã làm</i>, và tệ hơn: nghiệp vụ bị chặn chỉ vì nhật ký không ghi được).
     * Test {@code auditRowSurvivesARollbackOfTheCallersTransaction} ghim CHÍNH đánh đổi này để nó không
     * bị ai đó "sửa" như một bug.
     *
     * <p>⚠️ {@code REQUIRES_NEW} giữ HAI connection cùng lúc (của caller đang treo + của chính nó) trong
     * suốt lời gọi. Với pool mặc định của Hikari điều đó an toàn ở tải hiện tại, nhưng nó là một ràng buộc
     * mới về pool — ghi ra để lần nào có ai chỉnh {@code spring.datasource.hikari.maximum-pool-size} thì
     * biết là có thứ phụ thuộc vào nó.
     */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String workspaceId, String profileId, String actorUserId,
                       String action, String targetType, String targetId) {
        write(workspaceId, profileId, actorUserId, action, targetType, targetId, null, null);
    }

    /** Same transaction rule as the six-argument form above (REQUIRES_NEW); see its javadoc. */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String workspaceId, String profileId, String actorUserId,
                       String action, String targetType, String targetId,
                       Map<String, Object> beforeData, Map<String, Object> afterData) {
        write(workspaceId, profileId, actorUserId, action, targetType, targetId, beforeData, afterData);
    }

    private void write(String workspaceId, String profileId, String actorUserId,
                       String action, String targetType, String targetId,
                       Map<String, Object> beforeValues, Map<String, Object> afterValues) {

        // The caller's change set is real data: unlike reading the markers below, serialising it is not swallowed.
        String beforeDataJson = beforeValues == null ? null : objectMapper.writeValueAsString(beforeValues);
        Map<String, Object> afterData = afterValues == null ? new LinkedHashMap<>() : new LinkedHashMap<>(afterValues);
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.getPrincipal() instanceof CustomUserDetails userDetails) {
                String impId = userDetails.getImpersonatorId();
                if (impId != null) {
                    afterData.put("impersonatorId", impId);
                }
            }
            // BG7 E2 (D-BG7-13): thao tác đi qua máy chủ MCP — filter của /api/mcp đặt MDC via=mcp + mcpTokenId. Đọc MDC chứ không
            // import `mcp` (module lá, không ai được phụ thuộc vào nó). Cùng khuôn impersonatorId: không đổi schema.
            if ("mcp".equals(MDC.get("via"))) {
                afterData.put("via", "mcp");
                String tokenId = MDC.get("mcpTokenId");
                if (tokenId != null) {
                    afterData.put("mcpTokenId", tokenId);
                }
            }
        } catch (Exception e) {
            // Ignore if security context is not available
        }
        String afterDataJson = afterData.isEmpty() ? null : objectMapper.writeValueAsString(afterData);

        auditLogRepository.save(AuditLog.builder()
                .workspaceId(workspaceId)
                // P7 D11 — trục tenant thứ hai. Nullable có chủ ý; xem javadoc AuditLogService.
                .profileId(profileId)
                .actorUserId(actorUserId)
                .action(action)
                .targetType(targetType)
                .targetId(targetId)
                .beforeData(beforeDataJson)
                .afterData(afterDataJson)
                .createdAt(LocalDateTime.now(clock))
                .build());
    }
}
