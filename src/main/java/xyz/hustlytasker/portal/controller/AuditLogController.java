package xyz.hustlytasker.portal.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.portal.dto.response.AuditActorResponse;
import xyz.hustlytasker.portal.dto.response.AuditLogResponse;
import xyz.hustlytasker.portal.service.AuditLogFilter;
import xyz.hustlytasker.portal.service.AuditLogQueryService;

import java.time.LocalDateTime;
import java.util.List;

/**
 * P7 · Audit log — đường ĐỌC. Trước lượt này bảng {@code AuditLog} có 15 điểm GHI đang chạy thật và
 * {@code grep AuditLog} trên mọi {@code *Controller.java} trả về <b>0 kết quả</b>: ghi vào bảng rồi nhưng
 * không API nào xem được. Đây là các endpoint đóng khoảng trống đó.
 *
 * <h2>SÁU endpoint, hai trục tenant</h2>
 * Sequence vẽ hai lối vào (msg#1 trang admin, msg#29 Mission Control) gọi <b>cùng ba action</b> nhưng qua
 * <b>hai guard khác nhau</b>. Ở đây là REST chứ không phải trang, nên hai lối vào thành hai nhóm route:
 * <ul>
 *   <li>{@code /workspaces/{workspaceId}/audit-logs...} — guard {@code WorkspaceRole.ADMIN}</li>
 *   <li>{@code /profiles/{profileId}/audit-logs...} — guard {@code ProfileRole.ADMIN}</li>
 * </ul>
 * Nhóm profile không phải bản sao cho đủ bộ: nó là <b>đường DUY NHẤT</b> đọc được 5 loại dòng có
 * {@code workspaceId = null} (hành động cấp profile: {@code BillingProfile}, {@code BonusConfig},
 * {@code ClientShareLink}). Bỏ nó là giấu khoảng một phần ba vết audit khỏi chính người có quyền xem.
 *
 * <h2>Ba route mỗi trục, không gộp thành một response (msg#3)</h2>
 * Diagram gọi ba action song song bằng {@code Promise.all}, mỗi cái tự guard. Gộp thành một endpoint trả cả
 * ba sẽ làm guard chạy một lần cho ba mục đích và khoá client vào việc luôn tải cả ba, kể cả khi chỉ đổi trang.
 *
 * <h2>KHÔNG có route ghi/sửa/xoá — ở mọi giai đoạn</h2>
 * State diagram: <i>"Đã ghi — bất biến, không update hay delete qua API"</i>. Một endpoint sửa nhật ký audit
 * phá đúng thứ làm nó có giá trị. Đây là ràng buộc thường trực, không phải "chưa làm".
 *
 * <h2>Vì sao KHÔNG dùng {@code Pageable} như {@link ClientRequestAdminController} bên cạnh</h2>
 * msg#12 vẽ {@code clamp pageSize 1..100} như một phần của chính action. {@code Pageable} do Spring resolve
 * mang mặc định riêng và trần riêng ({@code spring.data.web.pageable.max-page-size}, mặc định 2000), nên
 * dùng nó là để một tham số cấu hình ở nơi khác quyết định thứ diagram đã quyết. Nhận thẳng
 * {@code page}/{@code size} rồi để service kẹp — kẹp ở đúng một chỗ, và mọi caller (kể cả caller chưa viết)
 * thừa hưởng.
 *
 * <h2>Không rate limit, và đó là một lựa chọn đã cân nhắc</h2>
 * Diagram không vẽ rate limit cho ba action đọc này (khác {@code /unlock} của F08/F09, nơi diagram ghi rõ
 * {@code limitDb 5/60s}). Thêm vào là siết hành vi mà §1.1 xếp vào loại phải hỏi. Ghi ra đây để lượt
 * hardening sau biết là ĐÃ cân nhắc chứ không phải bỏ sót — xem checklist §5 G2.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "P7 · Audit log", description = "Đọc nhật ký audit — hai trục: theo Workspace và theo Profile")
public class AuditLogController {

    private final AuditLogQueryService auditLogQueryService;

    // ---- trục workspace ------------------------------------------------------------------------------

    @GetMapping("/api/v1/workspaces/{workspaceId}/audit-logs")
    @Operation(summary = "msg#12-18 getWorkspaceAuditLogs: nhật ký của Workspace, mới nhất trước, có lọc "
            + "và phân trang (yêu cầu ADMIN+ của Workspace). pageSize bị KẸP vào [1,100], mặc định 25 — "
            + "giá trị ngoài khoảng không gây lỗi. Khoảng ngày [from,to] ĐÓNG hai đầu, nhận ISO-8601 "
            + "datetime: gửi 'to=2026-09-03T00:00:00' sẽ loại chính ngày 3/9, muốn trọn ngày thì gửi "
            + "'2026-09-03T23:59:59'")
    public ResponseEntity<ApiResponse<Page<AuditLogResponse>>> workspaceAuditLogs(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String actorUserId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(required = false) Integer size
    ) {
        return ResponseEntity.ok(ApiResponse.success(auditLogQueryService.searchWorkspaceAuditLogs(
                userId, workspaceId, new AuditLogFilter(action, actorUserId, from, to), page, size)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/audit-logs/action-types")
    @Operation(summary = "getAuditLogActionTypes: các loại hành động ĐÃ TỪNG xảy ra trong Workspace này "
            + "— nguồn cho dropdown lọc, không phải danh sách hằng số (yêu cầu ADMIN+ của Workspace)")
    public ResponseEntity<ApiResponse<List<String>>> workspaceActionTypes(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                auditLogQueryService.getWorkspaceActionTypes(userId, workspaceId)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/audit-logs/actors")
    @Operation(summary = "getAuditLogActors: những người đã từng hành động trong Workspace này "
            + "(id/username/nickname). Dòng do cron ghi không có actor nên không xuất hiện ở đây, dù vẫn "
            + "nằm trong danh sách nhật ký (yêu cầu ADMIN+ của Workspace)")
    public ResponseEntity<ApiResponse<List<AuditActorResponse>>> workspaceActors(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                auditLogQueryService.getWorkspaceActors(userId, workspaceId)));
    }

    // ---- trục profile --------------------------------------------------------------------------------

    @GetMapping("/api/v1/profiles/{profileId}/audit-logs")
    @Operation(summary = "msg#29-34 (lối Mission Control): nhật ký của cả Profile — bao gồm CẢ những hành "
            + "động cấp profile không thuộc Workspace nào (BillingProfile, BonusConfig, ClientShareLink), "
            + "thứ các route /workspaces/... không bao giờ hiển thị. Yêu cầu ADMIN+ của Profile. Cùng quy "
            + "tắc lọc/phân trang với route Workspace")
    public ResponseEntity<ApiResponse<Page<AuditLogResponse>>> profileAuditLogs(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String actorUserId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(required = false) Integer size
    ) {
        return ResponseEntity.ok(ApiResponse.success(auditLogQueryService.searchProfileAuditLogs(
                userId, profileId, new AuditLogFilter(action, actorUserId, from, to), page, size)));
    }

    @GetMapping("/api/v1/profiles/{profileId}/audit-logs/action-types")
    @Operation(summary = "Bản Profile của getAuditLogActionTypes — gồm cả action cấp profile "
            + "(yêu cầu ADMIN+ của Profile)")
    public ResponseEntity<ApiResponse<List<String>>> profileActionTypes(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                auditLogQueryService.getProfileActionTypes(userId, profileId)));
    }

    @GetMapping("/api/v1/profiles/{profileId}/audit-logs/actors")
    @Operation(summary = "Bản Profile của getAuditLogActors (yêu cầu ADMIN+ của Profile)")
    public ResponseEntity<ApiResponse<List<AuditActorResponse>>> profileActors(
            @PathVariable String profileId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                auditLogQueryService.getProfileActors(userId, profileId)));
    }
}
